package io.github.andrewhnn.agent;

/** Reads and touches the screen as the shell user. Only these actions, no free commands. */
interface IPhoneService {
    /** The front window as JSON, see Node. Throws IllegalStateException when there is none. */
    String screen() = 1;
    void tap(int x, int y) = 2;
    void swipe(int x1, int y1, int x2, int y2, int ms) = 3;
    /** Replaces the text of the field at this point and presses its Enter. False when there is no field. */
    boolean type(int x, int y, String text) = 4;
    void key(int code) = 5;
    /** Shizuku calls this to end the process. */
    void destroy() = 16777114;
}
