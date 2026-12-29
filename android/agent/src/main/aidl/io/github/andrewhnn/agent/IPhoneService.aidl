package io.github.andrewhnn.agent;

/** Reads and touches the phone as the shell user. Only these actions, no free commands. A display is 0 for the real screen, or one from hide(). */
interface IPhoneService {
    /** All windows on the display as one JSON tree, see Node, in the form of Packed. Throws IllegalStateException when there is nothing to read. */
    byte[] screen(int display) = 1;
    void tap(int display, int x, int y) = 2;
    void swipe(int display, int x1, int y1, int x2, int y2, int ms) = 3;
    /** Replaces the text of the field at this point and presses its Enter when asked to, which can send it. False when there is no field. */
    boolean type(int display, int x, int y, String text, boolean enter) = 4;
    void key(int display, int code) = 5;

    /** Starts a hidden display, an upright phone screen of 1080 x 1920. Returns its number, or -1 when the phone refuses or is locked. */
    int hide() = 6;

    const int OPENED = 0;
    /** The user has the app in front of them, so it stays there. */
    const int IN_USE = 1;
    const int REFUSED = 2;
    /** It is on another hidden display, for a watch for example. */
    const int TAKEN = 3;
    /** Opens an app's activity, "package/class", on the display. */
    int launch(int display, String component) = 7;

    const int MOVED = 0;
    /** It is on the real screen but started again, so the steps have to be repeated there. */
    const int RESTARTED = 1;
    const int NOT_MOVED = 2;
    const int LOCKED = 3;
    /** Moves the app on this hidden display to the real screen, in front. Ends the hidden display when the app has arrived. */
    int show(int display) = 8;
    /** Ends a hidden display and what runs on it. Does nothing when it has ended already. */
    void leave(int display) = 9;

    const int SAME = 0;
    const int CHANGED = 1;
    /** The display has ended, or the app has left it, because the user opened it for example. */
    const int GONE = 2;
    /** Waits up to ms for something on the display to change. */
    int changed(int display, int ms) = 10;

    /** The functions other apps offer, as a JSON list. The limits are checked in Agent, see Functions. */
    String functions() = 11;
    /** Runs one with JSON arguments and returns its JSON result. */
    String call(String app, String id, String arguments) = 12;

    /** Lets changed() hear the real screen too. False when that would pause the user's accessibility services. */
    boolean follow() = 13;
    /** The real screen as screen() gives it, or nothing while an app in front protects its window, as banks and private tabs do. A single 0 when a web page is moving or loading: ask again in half a second. */
    byte[] unprotected() = 14;

    /** The text field with the cursor on the real screen while the keyboard is up, see Spot, or an empty text. Waits up to ms until that isn't before any more. Needs follow(). */
    String field(String before, int ms) = 15;
    /** Replaces what is in that field, when it still is spot and holds just what it was. False when the app didn't take it. Never presses Enter. */
    boolean fill(String spot, String was, String text) = 16;

    /**
     * Puts text in the place of was, in the plain text field of a web page in app that has the cursor and holds it once: 1 when that is done, 0 when it can't be.
     * 2 when was stands outside a web page, where the app does it itself. 3 when app shows neither a web page nor a field with it and the cursor:
     * a browser can keep its pages from Agent. 4 when there is a page, but not yet a field with the cursor that holds it.
     * 5 when Agent can't look without pausing the user's accessibility services.
     */
    int replace(String app, String was, String text) = 17;

    /** Turns a setting, the name of a Switch, on or off. */
    void turn(String setting, boolean on) = 20;
    /** 1 when that setting is on, 0 when it is off, -1 when the phone doesn't say. */
    int state(String setting) = 21;

    /** What the phone says about the apps that play something, see Session. It names what the user listens to, so it is never logged. */
    String players() = 22;
    /** Sets the volume of music and videos to one of the phone's levels. */
    void loud(int level) = 23;

    /** Has Android end its link to the assistant app and make a new one. Closes the assistant's card. */
    void relink() = 24;

    /** Shizuku calls this to end the process. */
    void destroy() = 16777114;
}
