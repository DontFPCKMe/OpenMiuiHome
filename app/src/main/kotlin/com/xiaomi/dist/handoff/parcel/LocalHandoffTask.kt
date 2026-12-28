package com.xiaomi.dist.handoff.parcel

import android.os.Parcel
import android.os.Parcelable
import androidx.annotation.Keep

// MiLink writes the fully qualified DeviceSummary class name inside each typed task.
@Keep
internal class DeviceSummary(val id: String, val type: Int, val name: String) : Parcelable {
    override fun writeToParcel(out: Parcel, flags: Int) {
        out.writeString(id)
        out.writeInt(type)
        out.writeString(name)
    }

    override fun describeContents() = 0

    companion object {
        @JvmField val CREATOR = object : Parcelable.Creator<DeviceSummary> {
            override fun createFromParcel(source: Parcel) =
                DeviceSummary(source.readString().orEmpty(), source.readInt(), source.readString().orEmpty())

            override fun newArray(size: Int) = arrayOfNulls<DeviceSummary>(size)
        }
    }
}

internal class LocalHandoffTask(
    val id: Int,
    val state: Int,
    val appId: Int,
    val device: DeviceSummary?,
    val supportsAppLink: Boolean,
    val lastActive: Long,
) : Parcelable {
    override fun writeToParcel(out: Parcel, flags: Int) {
        out.writeInt(id)
        out.writeInt(state)
        out.writeInt(appId)
        out.writeParcelable(device, flags)
        out.writeByte(if (supportsAppLink) 1 else 0)
        out.writeLong(lastActive)
    }

    override fun describeContents() = 0

    companion object {
        @JvmField val CREATOR = object : Parcelable.Creator<LocalHandoffTask> {
            override fun createFromParcel(source: Parcel) = LocalHandoffTask(
                source.readInt(), source.readInt(), source.readInt(),
                source.readParcelable(DeviceSummary::class.java.classLoader, DeviceSummary::class.java),
                source.readByte().toInt() != 0, source.readLong(),
            )

            override fun newArray(size: Int) = arrayOfNulls<LocalHandoffTask>(size)
        }
    }
}
