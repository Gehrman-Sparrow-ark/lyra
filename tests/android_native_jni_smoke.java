package com.lyricswidget.app;

// Host smoke test of the exact JNI symbols Kotlin calls. No APK or network.
final class NativeLyrics {
    static { System.loadLibrary("lyra_core"); }
    private native String dispatch(String input);
    private native double nativePosition(double now);
    private native int nativeTick(double now);

    private void contains(String request, String fragment) {
        String reply = dispatch(request);
        if (!reply.contains(fragment)) throw new AssertionError(request + " => " + reply);
    }

    public static void main(String[] args) {
        NativeLyrics bridge = new NativeLyrics();
        bridge.contains("{\"op\":\"init\"}", "\"speed\":100");
        bridge.contains("{\"op\":\"parse\",\"text\":\"[00:01.20]বাংলা 😃\\n[offset:-80]\"}",
            "[[[1.2,\"বাংলা 😃\"]],-80]");
        bridge.contains("{\"op\":\"media\",\"has\":true,\"title\":\"Test\",\"artist\":\"Lyra\","
            + "\"now\":1,\"known\":true,\"position\":15,\"playing\":true,\"rate\":1.5}", "\"type\":\"local\"");
        if (Math.abs(bridge.nativePosition(3.0) - 18.0) > .0001) throw new AssertionError("clock projection");
        bridge.contains("{\"op\":\"localResult\",\"g\":1,\"now\":3,\"result\":{\"net_errors\":0,\"candidates\":["
            + "{\"title\":\"Test\",\"artist\":\"Lyra\",\"album\":\"\",\"source\":\"local\",\"duration\":30,"
            + "\"score\":2,\"path\":\"\",\"lrc\":\"[00:01]First\\n[00:19]Second\"}]}}", "\"source\":\"Local");
        if (bridge.nativeTick(3.0) != 0 || bridge.nativeTick(4.0) != 1) throw new AssertionError("line selection");
        bridge.contains("{\"op\":\"media\",\"has\":true,\"title\":\"Test\",\"artist\":\"Lyra\","
            + "\"now\":4,\"known\":true,\"position\":0,\"playing\":false,\"rate\":1.5}", "\"idx\":-1");
        if (bridge.nativePosition(8.0) != 0.0) throw new AssertionError("paused seek");
        System.out.println("Android JNI: Unicode LRC, native media lifecycle, line selection, paused seek passed");
    }
}
