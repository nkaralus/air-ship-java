package com.nkaralus.airship.cora;

/**
 * Push-to-Talk state: held whenever EITHER binding is down (the keyboard key, V by default, or the mouse side button, Button 4 by default), so
 * both start and stop capture identically. {@link #update} reports the edges; holding both and releasing one is still "held".
 */
public final class PushToTalk {
    public enum Edge { NONE, START, STOP }

    private boolean held;

    /** Feed both bindings every client tick; returns START when talking begins and STOP when the last held binding is released. */
    public Edge update(boolean keyDown, boolean mouseDown) {
        boolean now = keyDown || mouseDown;
        if (now == held) {
            return Edge.NONE;
        }
        held = now;
        return now ? Edge.START : Edge.STOP;
    }

    public boolean isHeld() {
        return held;
    }
}
