package com.xiaomi.mirror

import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import androidx.annotation.Keep

// The Mirror call provider uses named Parcelables with a versioned Bundle payload.
@Keep
internal class MirrorDesktopInfo(val data: Bundle) : Parcelable {
    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeBundle(data)
    override fun describeContents() = 0

    companion object CREATOR : Parcelable.Creator<MirrorDesktopInfo> {
        override fun createFromParcel(source: Parcel) =
            MirrorDesktopInfo(source.readBundle(MirrorDesktopInfo::class.java.classLoader) ?: Bundle.EMPTY)

        override fun newArray(size: Int) = arrayOfNulls<MirrorDesktopInfo>(size)
    }
}

@Keep
internal class RemoteDeviceInfo(val data: Bundle) : Parcelable {
    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeBundle(data)
    override fun describeContents() = 0

    companion object CREATOR : Parcelable.Creator<RemoteDeviceInfo> {
        override fun createFromParcel(source: Parcel) =
            RemoteDeviceInfo(source.readBundle(RemoteDeviceInfo::class.java.classLoader) ?: Bundle.EMPTY)

        override fun newArray(size: Int) = arrayOfNulls<RemoteDeviceInfo>(size)
    }
}
