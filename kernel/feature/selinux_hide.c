// SPDX-License-Identifier: GPL-2.0-only
/*
 * Copyright (C) 2026 \xx
 *
 * This file is a downstream extension and NOT affiliated, endorsed by,
 * or maintained by the official KernelSU developers.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2 as
 * published by the Free Software Foundation.
 *
 */

/**
 *  NOTE: this isnt the fullblown thing like upstream's where we straight up backport
 *  SELinux. This is just questionable to do when we want to support a plethora of
 *  non-standard kernels.
 *
 *  While what we are doing here is kinda improper, for most cases this should be
 *  more than enough.
 *
 *  this will hook the ff:
 *	sel_open_handle_status
 *	selinux_transaction_write
 *	selinux_setprocattr
 *	slow_avc_audit (attempt, not available upstream)
 *
 *  our goal for this one is to be self contained as much as possible
 *  with only one call from ksu's initcall.
 *
 */

// enabled by default
static bool ksu_selinux_hide_enabled __read_mostly = true;

/*
 * selinux_hide deny override (KernelSU-Next #1795, adapted): opt-in edges
 * whose permission bit is stripped from the /sys/fs/selinux/access answer
 * handed to app UIDs, even when the live policy allows it. The live policy
 * and AVC enforcement are never touched; only the query answer is masked,
 * under the same enabled + seccomp + uid>=10000 gates as the rest of
 * selinux_hide. An empty list (the default) changes nothing.
 *
 * Unlike upstream there is no backup_sepolicy here, so names are resolved
 * against the live policydb and the resolved values are tagged with the
 * policy generation (latest_granting) they were resolved under. That
 * generation also moves on every KSU sepolicy batch, so on a mismatch the
 * mask fails open for that query and the stored names are re-resolved
 * against the current policy (edges whose names vanished are dropped)
 * instead of ever masking with stale values. Storage reuses the hazptr
 * list machinery from selinux_hide.h; writers swap a whole new generation
 * under ksu_sh_deny_mutex.
 */
#if LINUX_VERSION_CODE < KERNEL_VERSION(5, 9, 0)
#define ksu_sh_symtab_search(s, name) hashtab_search((s)->table, name)
#else
#define ksu_sh_symtab_search(s, name) symtab_search(s, name)
#endif

#define KSU_SH_DENY_MAX_ENTRIES 64
#define KSU_SH_DENY_NAME_MAX 128

struct ksu_sh_deny_entry {
	u32 stype;
	u32 ttype;
	u32 perms_mask;
	u16 tclass;
	u16 reserved;
	char stype_name[KSU_SH_DENY_NAME_MAX];
	char ttype_name[KSU_SH_DENY_NAME_MAX];
	char class_name[KSU_SH_DENY_NAME_MAX];
	char perm_name[KSU_SH_DENY_NAME_MAX];
};

struct ksu_sh_deny_list {
	u32 count;
	u32 generation;
	struct ksu_sh_deny_entry entries[];
};

static struct ksu_hide_buf *ksu_sh_deny_list_buf __read_mostly = nullptr;
static DEFINE_MUTEX(ksu_sh_deny_mutex);

static struct ksu_sh_deny_list *ksu_sh_deny_list_of(struct ksu_hide_buf *buf)
{
	return buf ? (struct ksu_sh_deny_list *)buf->data : NULL;
}

static struct ksu_hide_buf *ksu_sh_deny_alloc_buf(u32 count)
{
	size_t len = sizeof(struct ksu_sh_deny_list) + count * sizeof(struct ksu_sh_deny_entry);
	struct ksu_hide_buf *buf = kzalloc(sizeof(*buf) + len, GFP_KERNEL);

	if (buf)
		buf->len = len;
	return buf;
}

/* Caller holds ksu_sh_deny_mutex. */
static void ksu_sh_deny_swap_locked(struct ksu_hide_buf *new_buf)
{
	struct ksu_hide_buf *old_buf = __atomic_exchange_n(&ksu_sh_deny_list_buf, new_buf, __ATOMIC_ACQ_REL);

	ksu_selinux_hide_hazptr_free(old_buf);
}

static bool ksu_sh_deny_resolve_entry(struct policydb *db, struct ksu_sh_deny_entry *entry)
{
	struct type_datum *stype = ksu_sh_symtab_search(&db->p_types, entry->stype_name);
	struct type_datum *ttype = ksu_sh_symtab_search(&db->p_types, entry->ttype_name);
	struct class_datum *cls = ksu_sh_symtab_search(&db->p_classes, entry->class_name);
	struct perm_datum *perm;

	if (!stype || stype->attribute || !ttype || ttype->attribute || !cls)
		return false;

	perm = ksu_sh_symtab_search(&cls->permissions, entry->perm_name);
	if (!perm && cls->comdatum)
		perm = ksu_sh_symtab_search(&cls->comdatum->permissions, entry->perm_name);
	if (!perm || !perm->value || perm->value > 32)
		return false;

	entry->stype = stype->value;
	entry->ttype = ttype->value;
	entry->tclass = cls->value;
	entry->perms_mask = 1U << (perm->value - 1);
	return true;
}

/* Parse one [u32 len][len bytes][\0] string, like the sepolicy payload. */
static int ksu_sh_deny_read_name(const u8 **cur, const u8 *end, char *out)
{
	u32 len;

	if ((size_t)(end - *cur) < sizeof(len))
		return -EINVAL;
	memcpy(&len, *cur, sizeof(len));
	*cur += sizeof(len);

	if (!len || len >= KSU_SH_DENY_NAME_MAX || (size_t)(end - *cur) < (size_t)len + 1)
		return -EINVAL;
	if (memchr(*cur, '\0', len) || (*cur)[len] != '\0')
		return -EINVAL;

	memcpy(out, *cur, len);
	out[len] = '\0';
	*cur += len + 1;
	return 0;
}

int ksu_selinux_hide_set_deny(void __user *data, u64 len)
{
	struct ksu_hide_buf *new_buf = NULL;
	struct ksu_sh_deny_list *list;
	struct ksu_selinux_policy_view view;
	u8 *payload = NULL;
	const u8 *cur, *end;
	u32 count = 0;
	int ret;

	if (!len) {
		mutex_lock(&ksu_sh_deny_mutex);
		ksu_sh_deny_swap_locked(NULL);
		mutex_unlock(&ksu_sh_deny_mutex);
		pr_info("selinux_hide: deny override cleared\n");
		return 0;
	}
	if (len > 64U * 1024U)
		return -E2BIG;

	payload = kvmalloc((size_t)len, GFP_KERNEL);
	if (!payload)
		return -ENOMEM;
	if (copy_from_user(payload, data, (size_t)len)) {
		ret = -EFAULT;
		goto out_free_payload;
	}

	new_buf = ksu_sh_deny_alloc_buf(KSU_SH_DENY_MAX_ENTRIES);
	if (!new_buf) {
		ret = -ENOMEM;
		goto out_free_payload;
	}
	list = ksu_sh_deny_list_of(new_buf);

	cur = payload;
	end = payload + (size_t)len;
	while (cur < end) {
		struct ksu_sh_deny_entry *entry;

		if (count >= KSU_SH_DENY_MAX_ENTRIES) {
			ret = -E2BIG;
			goto out_free_new_buf;
		}
		entry = &list->entries[count];
		ret = ksu_sh_deny_read_name(&cur, end, entry->stype_name);
		if (ret)
			goto out_free_new_buf;
		ret = ksu_sh_deny_read_name(&cur, end, entry->ttype_name);
		if (ret)
			goto out_free_new_buf;
		ret = ksu_sh_deny_read_name(&cur, end, entry->class_name);
		if (ret)
			goto out_free_new_buf;
		ret = ksu_sh_deny_read_name(&cur, end, entry->perm_name);
		if (ret)
			goto out_free_new_buf;
		count++;
	}
	list->count = count;

	/* Resolve against the live policy; the whole SET is rejected on any
	 * unknown type, class or permission, leaving the old list in place. */
	if (!ksu_selinux_policy_view_acquire(&view, true)) {
		ret = -ENODEV;
		goto out_free_new_buf;
	}
	ret = 0;
	for (u32 i = 0; i < count; i++) {
		if (!ksu_sh_deny_resolve_entry(view.db, &list->entries[i])) {
			ret = -EINVAL;
			break;
		}
	}
	list->generation = view.generation;
	ksu_selinux_policy_view_release(&view);
	if (ret)
		goto out_free_new_buf;

	mutex_lock(&ksu_sh_deny_mutex);
	ksu_sh_deny_swap_locked(new_buf);
	mutex_unlock(&ksu_sh_deny_mutex);
	pr_info("selinux_hide: applied %u deny override entries\n", count);
	kvfree(payload);
	return 0;

out_free_new_buf:
	kfree(new_buf);
out_free_payload:
	kvfree(payload);
	return ret;
}

/*
 * Re-resolve the stored names after a policy generation change. Only one
 * thread heals (trylock); everyone else fails open for that query. Edges
 * whose names no longer resolve are dropped, never masked stale.
 */
static void ksu_sh_deny_heal(void)
{
	struct ksu_sh_deny_list *old_list;
	struct ksu_hide_buf *new_buf;
	struct ksu_sh_deny_list *new_list;
	struct ksu_selinux_policy_view view;
	u32 kept = 0;

	if (!mutex_trylock(&ksu_sh_deny_mutex))
		return;

	/* Stable under the mutex: swaps only happen here or in SET. */
	old_list = ksu_sh_deny_list_of(ksu_sh_deny_list_buf);
	if (!old_list || !old_list->count)
		goto out_unlock;

	new_buf = ksu_sh_deny_alloc_buf(old_list->count);
	if (!new_buf)
		goto out_unlock;
	new_list = ksu_sh_deny_list_of(new_buf);

	if (!ksu_selinux_policy_view_acquire(&view, true)) {
		kfree(new_buf);
		goto out_unlock;
	}
	if (view.generation == old_list->generation) {
		ksu_selinux_policy_view_release(&view);
		kfree(new_buf);
		goto out_unlock;
	}
	for (u32 i = 0; i < old_list->count; i++) {
		struct ksu_sh_deny_entry *entry = &new_list->entries[kept];

		memcpy(entry->stype_name, old_list->entries[i].stype_name, KSU_SH_DENY_NAME_MAX);
		memcpy(entry->ttype_name, old_list->entries[i].ttype_name, KSU_SH_DENY_NAME_MAX);
		memcpy(entry->class_name, old_list->entries[i].class_name, KSU_SH_DENY_NAME_MAX);
		memcpy(entry->perm_name, old_list->entries[i].perm_name, KSU_SH_DENY_NAME_MAX);
		if (ksu_sh_deny_resolve_entry(view.db, entry))
			kept++;
	}
	new_list->count = kept;
	new_list->generation = view.generation;
	ksu_selinux_policy_view_release(&view);

	ksu_sh_deny_swap_locked(new_buf);
	pr_info("selinux_hide: deny override re-resolved, %u entries kept\n", kept);
out_unlock:
	mutex_unlock(&ksu_sh_deny_mutex);
}

/*
 * sidtab_search is not exported on any branch (on >=5.10 it is an inline
 * over the equally unexported sidtab_search_entry), so resolve it through
 * kallsyms like the other non-exported symbols selinux_hide relies on.
 * Without it the arm64 mask fails open; the classic path masks by name.
 */
static u32 ksu_sh_sid_type(struct sidtab *sidtab, u32 sid)
{
#if defined(CONFIG_KALLSYMS)
	static void *search_fn;
	static int search_state; /* 0 unknown, 1 resolved, -1 absent */
	struct context *ctx = NULL;

	if (!sidtab)
		return 0;
	if (!READ_ONCE(search_state)) {
#if LINUX_VERSION_CODE >= KERNEL_VERSION(5, 10, 0)
		WRITE_ONCE(search_fn, (void *)kallsyms_lookup_retry("sidtab_search_entry"));
#else
		WRITE_ONCE(search_fn, (void *)kallsyms_lookup_retry("sidtab_search"));
#endif
		WRITE_ONCE(search_state, READ_ONCE(search_fn) ? 1 : -1);
		if (!READ_ONCE(search_fn))
			pr_info("selinux_hide: sidtab search unresolved, deny override mask off\n");
	}
	if (READ_ONCE(search_state) < 0)
		return 0;

#if LINUX_VERSION_CODE >= KERNEL_VERSION(5, 10, 0)
	struct sidtab_entry *entry = ((struct sidtab_entry *(*)(struct sidtab *, u32))READ_ONCE(search_fn))(sidtab, sid);

	if (entry)
		ctx = &entry->context;
#else
	ctx = ((struct context *(*)(struct sidtab *, u32))READ_ONCE(search_fn))(sidtab, sid);
#endif
	return ctx ? ctx->type : 0;
#else
	return 0;
#endif
}

u32 ksu_selinux_hide_deny_mask_for_sids(u32 ssid, u32 tsid, u16 tclass)
{
	/* Default state is no deny list at all: answer without pinning the
	 * hazptr slot or taking the policy view. A concurrent SET racing this
	 * read may be missed by this one query, the same race the hazptr load
	 * below already had. The pointer itself is never dereferenced here. */
	if (!READ_ONCE(ksu_sh_deny_list_buf))
		return 0;

	for (int attempt = 0; attempt < 2; attempt++) {
		struct ksu_hide_buf *buf = ksu_selinux_hide_get_buf(&ksu_sh_deny_list_buf);
		struct ksu_sh_deny_list *list = ksu_sh_deny_list_of(buf);
		struct ksu_selinux_policy_view view;
		u32 stype, ttype, mask = 0;

		if (!list || !list->count) {
			ksu_selinux_hide_put_buf(NULL);
			return 0;
		}
		if (!ksu_selinux_policy_view_acquire(&view, false)) {
			ksu_selinux_hide_put_buf(NULL);
			return 0;
		}
		if (list->generation != view.generation) {
			ksu_selinux_policy_view_release(&view);
			/* drop the hazptr pin before sleeping in heal */
			ksu_selinux_hide_put_buf(NULL);
			ksu_sh_deny_heal();
			continue;
		}
		stype = ksu_sh_sid_type(view.sidtab, ssid);
		ttype = ksu_sh_sid_type(view.sidtab, tsid);
		if (stype && ttype) {
			for (u32 i = 0; i < list->count; i++) {
				const struct ksu_sh_deny_entry *entry = &list->entries[i];

				if (entry->tclass == tclass && entry->stype == stype && entry->ttype == ttype)
					mask |= entry->perms_mask;
			}
		}
		ksu_selinux_policy_view_release(&view);
		ksu_selinux_hide_put_buf(NULL);
		return mask;
	}
	return 0;
}

/* Type field of a context string ("u:r:system_server:s0" -> "system_server"). */
static bool ksu_sh_context_type(const char *ctx, char *out, size_t out_len)
{
	const char *first = strchr(ctx, ':');
	const char *second, *third;
	size_t len;

	if (!first)
		return false;
	second = strchr(first + 1, ':');
	if (!second)
		return false;
	third = strchr(second + 1, ':');
	len = third ? (size_t)(third - (second + 1)) : strlen(second + 1);
	if (!len || len >= out_len)
		return false;
	memcpy(out, second + 1, len);
	out[len] = '\0';
	return true;
}

/*
 * Deny mask for a classic /sys/fs/selinux/access query, which reaches this
 * path as raw text ("scontext tcontext class") with no sids. The stock
 * handler has already parsed those tokens once; re-parsing them here is
 * only needed when a deny list is actually configured, so the query is
 * parsed at most once and only after the list and its policy generation
 * check out. With no deny list (the default) a valid access query pays
 * none of this, matching the stock cost upstream #4129 restored by
 * dropping its dual-policy re-parse.
 */
u32 ksu_selinux_hide_deny_mask_for_query(const char *query)
{
	char sctx[128], tctx[128], cls[128];
	char stype[128], ttype[128];
	bool parsed = false;

	if (!query || !READ_ONCE(ksu_sh_deny_list_buf))
		return 0;

	for (int attempt = 0; attempt < 2; attempt++) {
		struct ksu_hide_buf *buf = ksu_selinux_hide_get_buf(&ksu_sh_deny_list_buf);
		struct ksu_sh_deny_list *list = ksu_sh_deny_list_of(buf);
		struct ksu_selinux_policy_view view;
		u32 mask = 0;

		if (!list || !list->count) {
			ksu_selinux_hide_put_buf(NULL);
			return 0;
		}
		if (!ksu_selinux_policy_view_acquire(&view, false)) {
			ksu_selinux_hide_put_buf(NULL);
			return 0;
		}
		if (list->generation != view.generation) {
			ksu_selinux_policy_view_release(&view);
			ksu_selinux_hide_put_buf(NULL);
			ksu_sh_deny_heal();
			continue;
		}
		if (!parsed) {
			parsed = sscanf(query, "%127s %127s %127s", sctx, tctx, cls) == 3 &&
				 ksu_sh_context_type(sctx, stype, sizeof(stype)) &&
				 ksu_sh_context_type(tctx, ttype, sizeof(ttype));
			if (!parsed) {
				ksu_selinux_policy_view_release(&view);
				ksu_selinux_hide_put_buf(NULL);
				return 0;
			}
		}
		for (u32 i = 0; i < list->count; i++) {
			const struct ksu_sh_deny_entry *entry = &list->entries[i];

			if (!strcmp(entry->stype_name, stype) && !strcmp(entry->ttype_name, ttype) &&
			    !strcmp(entry->class_name, cls))
				mask |= entry->perms_mask;
		}
		ksu_selinux_policy_view_release(&view);
		ksu_selinux_hide_put_buf(NULL);
		return mask;
	}
	return 0;
}

// selinux_setprocattr handler
static __always_inline int ksu_hide_setprocattr_inline(const char *name, void *value, size_t size)
{
	if (unlikely(!ksu_selinux_hide_enabled))
		return 0;

	// only hook when seccomp is enabled
	if (!ksu_is_seccomp_enabled())
		return 0;

	// only appuid
	if (current_uid().val < 10000)
		return 0;

	if (!size)
		return 0;

	if (!name)
		return 0;

	constexpr char c[] = "current";
	if (!!memcmp_inline(name, c, sizeof(c)))
		return 0;

	char *str = (char *)value;
	if (!str || !str[0])
		return 0;

	/* Constant-cost tail. The verdict only selects the byte value; the store
	 * itself and the padding allocation run for every payload, so a tracked
	 * context and an untracked one cost the same inside this hook. The
	 * detector times write() to /proc/self/attr/current with a tracked type
	 * against an invalid one and flags any reproducible gap. */
	const bool destroy = ksu_should_destroy_context(str, size, true);

	replace_after_second_colon_cond((char *)str, size, destroy);

	do_useless_alloc(size);

	if (IS_ENABLED(CONFIG_KSU_DEBUG) && destroy)
		pr_info("selinux_hide: setprocattr: destroy: %.*s\n", (int)size, str);

	return 0;
}

static __always_inline int ksu_hide_setxattr_inline(const char *name, void *value, size_t size)
{
	if (unlikely(!ksu_selinux_hide_enabled))
		return 0;

	// only hook when seccomp is enabled
	if (!ksu_is_seccomp_enabled())
		return 0;

	// only appuid
	if (current_uid().val < 10000)
		return 0;

	if (!size)
		return 0;

	if (!name)
		return 0;

//	pr_info("%s: name: %s value: %s sz: %u \n", __func__, name, (char *)value, size);
	constexpr char c[] = "security.selinux";
	if (!!memcmp_inline(name, c, sizeof(c)))
		return 0;

	char *str = (char *)value;
	if (!str || !str[0])
		return 0;

	/* Same constant-cost shape as the setprocattr hook. */
	const bool destroy = ksu_should_destroy_context(str, size, true);

	replace_after_second_colon_cond((char *)str, size, destroy);

	do_useless_alloc(size);

	if (IS_ENABLED(CONFIG_KSU_DEBUG) && destroy) {
		/* Debug builds only: the audit burst is far more expensive than
		 * the rewrite and would itself be a timing tell. */
#if LINUX_VERSION_CODE >= KERNEL_VERSION(3, 5, 0) && defined(CONFIG_AUDIT)
		for (int i = 0; i < 16; i++) {
			struct audit_buffer *ab = audit_log_start(audit_context(), GFP_ATOMIC, AUDIT_SELINUX_ERR);
			if (!i) {
				audit_log_format(ab, "op=setxattr invalid_context=");
				audit_log_n_untrustedstring(ab, str, size);
			} else
				audit_log_format(ab, "");
			audit_log_end(ab);
		}
#endif
		pr_info("selinux_hide: inode_setxattr: destroy: %.*s\n", (int)size, str);
	}

	return 0;
}

// selinux_transaction_write hijack
static ssize_t (*selinux_transaction_write_fn)(struct file *file, const char __user *buf, size_t size, loff_t *pos) __read_mostly = nullptr;
static __nocfi ssize_t ksu_selinux_transaction_write(struct file *file, const char __user *buf, size_t size, loff_t *pos)
{
	if (unlikely(!ksu_selinux_hide_enabled))
		goto skip_destroy;

	if (!ksu_is_seccomp_enabled())
		goto skip_destroy;

	if (current_uid().val < 10000)
		goto skip_destroy;

#define SEL_CONTEXT 5
#define SEL_ACCESS 6
	ino_t ino = file_inode(file)->i_ino;
	if (ino != SEL_CONTEXT && ino != SEL_ACCESS)
		goto skip_destroy;

	// two cachelines
	char kbuf[128];
	size_t len = (size < 128) ? size : 127;

	if (!!copy_from_user(kbuf, buf, len))
		goto skip_destroy;

	kbuf[len] = '\0';
	/* Scan only what the stock parser consumes: a context is a
	 * NUL-terminated string, an access query is three tokens. Scanning the
	 * full write buffer would also match a hidden-type token planted past
	 * the parsed region, which the stock parser never sees. */
	/* Constant-cost padding: paid whether or not the payload is tracked,
	 * so the early -EINVAL return is not measurably cheaper than the
	 * stock parse path. */
	do_useless_alloc(len);

	const bool destroy = ksu_should_destroy_context(kbuf, ksu_selinux_parsed_len(kbuf, len, ino == SEL_CONTEXT), false);

	if (destroy) {
		if (IS_ENABLED(CONFIG_KSU_DEBUG))
			pr_info("selinux_hide: selinux_transaction_write: destroy: %s \n", kbuf);
		if (ino == SEL_CONTEXT) {
			/* Rewrite and let the stock handler reject it, so both
			 * outcomes pay the same parse. */
			replace_after_second_colon(kbuf, len);
			if (copy_to_user((void __user *)buf, kbuf, len))
				return -EFAULT;
		} else {
			return -EINVAL;
		}
	}

	ssize_t ret = selinux_transaction_write_fn(file, buf, size, pos);
	if (!(ret > 0))
		return ret;

	if (ino != SEL_ACCESS)
		return ret;

	// simple_transaction_get()
	struct simple_transaction_argresp *ar = file->private_data;
	if (!ar)
		return ret;

	uint32_t avd_allowed, ff, avd_auditallow, avd_auditdeny, avd_seqno, avd_flags;
	if (sscanf(ar->data, "%x %x %x %x %u %x", &avd_allowed, &ff, &avd_auditallow, &avd_auditdeny, &avd_seqno, &avd_flags) != 6)
		return ret;

	if (IS_ENABLED(CONFIG_KSU_DEBUG))
		pr_info("ar->data: before: %s \n", ar->data);

	/* Deny override: mask by the queried names, this path has no sids.
	 * The query text is only re-parsed when a deny list is configured. */
	avd_allowed &= ~ksu_selinux_hide_deny_mask_for_query(kbuf);

	avd_seqno = 1; // simple_transaction_set()
	ar->size = scnprintf(ar->data, SIMPLE_TRANSACTION_LIMIT, "%x %x %x %x %u %x", avd_allowed, ff, avd_auditallow, avd_auditdeny, avd_seqno, avd_flags);

	if (IS_ENABLED(CONFIG_KSU_DEBUG))
		pr_info("ar->data: after: %s \n", ar->data);

	return ret;

skip_destroy:
	return selinux_transaction_write_fn(file, buf, size, pos);
}

static void ksu_init_hook_transaction_ops_write()
{
	struct path path;
	const char *selinux_context = "/sys/fs/selinux/context";

	int error = kern_path(selinux_context, LOOKUP_FOLLOW, &path);
	if (error) {
		pr_info("selinux_hide: kern_path err: %d\n", error);
		return;
	}

	pr_info("selinux_hide: kern_path %s ok!\n", selinux_context);

	if (!path.dentry)
		goto bail_out;

	if (!d_inode(path.dentry))
		goto bail_out;		

	struct file_operations *fops = (struct file_operations *)d_inode(path.dentry)->i_fop;
	if (!fops)
		goto bail_out;

	if (!fops->write)
		goto bail_out;

	pr_info("selinux_hide: found transaction_ops->write at 0x%lx \n", (uintptr_t)fops->write);
	selinux_transaction_write_fn = fops->write;

	int ret = patch_ro_slot((uintptr_t)&fops->write, (uintptr_t)ksu_selinux_transaction_write);
	pr_info("selinux_hide: transaction_ops->write hijack ret: %d\n", ret);

bail_out:
	path_put(&path);
}

// sel_open_handle_status hijack
#if LINUX_VERSION_CODE < KERNEL_VERSION(6, 4, 0) && defined(KSU_COMPAT_HAS_SELINUX_STATE)
extern struct selinux_state selinux_state;
#define ksu_selinux_kernel_status_page() selinux_kernel_status_page(&selinux_state)
#else
#define ksu_selinux_kernel_status_page() selinux_kernel_status_page()
#endif

static struct page *ksu_fake_status_page __read_mostly = nullptr;
static int ksu_prepare_fake_status_page()
{
	struct page *real_page = ksu_selinux_kernel_status_page();
	if (!real_page)
		return -ENOMEM;

	// this is the page we present
	struct page *new_page = alloc_page(GFP_KERNEL | __GFP_ZERO);
	if (!new_page)
		return -ENOMEM;

	// we will leak one page but thats fine
	// not a leak when it is used forever :)
	struct selinux_kernel_status *real_status = page_address(real_page);
	struct selinux_kernel_status *fake_status = page_address(new_page);
    
	memcpy(fake_status, real_status, sizeof(*real_status));

	fake_status->enforcing = 1;
#if LINUX_VERSION_CODE >= KERNEL_VERSION(6, 12, 0)
	fake_status->sequence = 4;
	fake_status->policyload = 1;
#else
	fake_status->sequence = 0;
	fake_status->policyload = 0;
#endif

	ksu_fake_status_page = new_page;
    
	pr_info("selinux_hide: ksu_fake_status_page ready! seq=%d\n", fake_status->sequence);
            
	return 0;
}

static int (*sel_open_handle_status_fn)(struct inode *inode, struct file *filp) __read_mostly = nullptr;
static __nocfi int ksu_sel_open_handle_status(struct inode *inode, struct file *filp)
{
	if (unlikely(!ksu_selinux_hide_enabled))
		goto orig_page;

	if (!ksu_is_seccomp_enabled())
		goto orig_page;

	if (current_uid().val < 10000)
		goto orig_page;

	assume(!!ksu_fake_status_page);
	if (unlikely(!ksu_fake_status_page))
		goto orig_page;

	/* Let the stock open run first so the real status page is
	 * allocated under status_lock, then swap in the fake page
	 * (tiann #4128). The status fops have no release handler and
	 * neither page is freed per-file, so nothing leaks. */
	int ret = sel_open_handle_status_fn(inode, filp);
	if (ret)
		return ret;

	filp->private_data = ksu_fake_status_page;

	pr_info("selinux_hide: sel_open_handle_status: served fake_page\n");
	return 0;

orig_page:
	return sel_open_handle_status_fn(inode, filp);
}

static void ksu_init_hook_sel_handle_status_ops_open()
{
	struct path path;
	const char *selinux_status = "/sys/fs/selinux/status";

	int error = kern_path(selinux_status, LOOKUP_FOLLOW, &path);
	if (error) {
		pr_info("selinux_hide: kern_path err: %d\n", error);
		return;
	}
	
	pr_info("selinux_hide: kern_path %s ok!\n", selinux_status);

	if (!path.dentry)
		goto bail_out;

	if (!d_inode(path.dentry))
		goto bail_out;	

	struct file_operations *fops = (struct file_operations *)d_inode(path.dentry)->i_fop;
	if (!fops)
		goto bail_out;

	if (!fops->open)
		goto bail_out;

	pr_info("selinux_hide: found sel_handle_status_ops->open at 0x%lx\n", (uintptr_t)fops->open);

	sel_open_handle_status_fn = fops->open;

	int ret = patch_ro_slot((uintptr_t)&fops->open, (uintptr_t)ksu_sel_open_handle_status);
	pr_info("selinux_hide: sel_handle_status_ops->open hijack ret: %d\n", ret);

bail_out:
	path_put(&path);
}

// init kthread
static int ksu_selinux_hide_init_thread(void *data)
{
	set_user_nice(current, 19); // low prio

	if (*(volatile bool *)&ksu_vfs_read_hook)
		msleep(1000);

	const char *ksu_domain_args[] = { KERNEL_SU_DOMAIN, NULL };
	ksu_add_shit_to_list(KSU_SEPOLICY_CMD_TYPE, ksu_domain_args);

	const char *ksu_file_args[] = { KERNEL_SU_FILE, NULL };
	ksu_add_shit_to_list(KSU_SEPOLICY_CMD_TYPE, ksu_file_args);

	const char *init_adb_args[] = { "init", "adb_data_file", NULL };
	ksu_add_shit_to_list(KSU_SEPOLICY_CMD_NORMAL_PERM, init_adb_args);

	// we move this to a module instead
	// const char *adbroot_args[] = { "adbroot", NULL };
	// ksu_add_shit_to_list(KSU_SEPOLICY_CMD_TYPE, adbroot_args);

	int tries = 0;
try_again:
	if (!ksu_prepare_fake_status_page())
		goto page_ok;
		
	msleep(1000);
	tries = tries + 1;
	if (tries > 10)
		return 0;

	goto try_again;

page_ok:
#if defined(KSU_HAS_ARM64_SELINUX_HIDE)
	init_arm64_selinux_hide();
#else
	ksu_init_hook_sel_handle_status_ops_open();
	ksu_init_hook_transaction_ops_write();
#endif

	// selinux_setprocattr hook init is on lsm.
	
	// downstream/slow_avc_audit_defs.h
	ksu_init_slow_avc_audit_hook();

	return 0;
}

static int selinux_hide_feature_get(u64 *value)
{
	*value = ksu_selinux_hide_enabled ? 1 : 0;
	return 0;
}

static int selinux_hide_feature_set(u64 value)
{
	bool enable = value != 0;
	int ret = 0;

	if (enable == ksu_selinux_hide_enabled)
		return 0;

	pr_info("selinux_hide: set to %d\n", enable);

	if (enable)
		ksu_selinux_hide_enabled = true;
	else
		ksu_selinux_hide_enabled = false;

	return ret;
}

static const struct ksu_feature_handler selinux_hide_handler = {
	.feature_id = KSU_FEATURE_SELINUX_HIDE,
	.name = "selinux_hide",
	.get_handler = selinux_hide_feature_get,
	.set_handler = selinux_hide_feature_set,
};

void __init ksu_selinux_hide_init()
{
	ksu_selinux_hide_alloc_hazptr_slot();

	// we init this on a kthread
	kthread_run(ksu_selinux_hide_init_thread, NULL, "kthread");

	if (ksu_register_feature_handler(&selinux_hide_handler)) {
		pr_err("Failed to register selinux_hide feature handler\n");
	}
}

void __exit ksu_selinux_hide_exit()
{
	ksu_unregister_feature_handler(KSU_FEATURE_SELINUX_HIDE);
}

