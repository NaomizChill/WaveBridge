package com.ilya.tvstream.sender.shizuku;

import android.media.session.MediaSession.Token;
import android.os.ParcelFileDescriptor;

interface IShizukuAudioService {
    void registerClientToken(IBinder clientToken);
    String startCaptureLoopback(int sampleRateHz, in ParcelFileDescriptor writeFd, IBinder deathToken);
    void stopCapture();
    void destroy();
    boolean dispatchMediaCommand(in Token token, String targetPackage, String sessionTag, String actionName, long seekPositionMs);
}
