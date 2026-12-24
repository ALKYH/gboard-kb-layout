package com.experiment.gboardkb;

public final class HookContext {
    private final Object thisObject;
    private final Object[] args;

    public HookContext(Object thisObject, Object[] args) {
        this.thisObject = thisObject;
        this.args = args;
    }

    public Object thisObject() {
        return thisObject;
    }

    public Object[] args() {
        return args;
    }
}
