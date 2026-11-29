package com.example.stretchlauncher;

import android.content.Context;
import android.content.ContextWrapper;

public class FakeContext extends ContextWrapper {
    public FakeContext(Context base) {
        super(base);
    }

    @Override
    public String getPackageName() {
        return "com.android.shell";
    }

    public String getOpPackageName() {
        return "com.android.shell";
    }
}
