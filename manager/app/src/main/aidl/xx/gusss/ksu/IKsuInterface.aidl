// IKsuInterface.aidl
package xx.gusss.ksu;

import android.content.pm.PackageInfo;
import rikka.parcelablelist.ParcelableListSlice;

interface IKsuInterface {
    ParcelableListSlice<PackageInfo> getPackagesForAppList(boolean readHyperOsMetadata);

    int[] getUserIds();
}