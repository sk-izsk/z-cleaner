package com.zsk.zcleaner.access;

interface IShell {
    void destroy() = 16777114;
    /** Output, then a zero byte and the exit code. */
    ParcelFileDescriptor run(in String[] args, int timeoutSeconds) = 1;
}
