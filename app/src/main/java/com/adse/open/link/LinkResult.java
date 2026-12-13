package com.adse.open.link;

/* loaded from: classes.dex */
public class LinkResult<T> {
    private int code;
    private T data;

    public int getCode() {
        return this.code;
    }

    public T getData() {
        return this.data;
    }

    public void setCode(int i) {
        this.code = i;
    }

    public void setData(T t) {
        this.data = t;
    }

    public String toString() {
        return "LinkResult{code=" + this.code + ", data=" + this.data + '}';
    }
}
