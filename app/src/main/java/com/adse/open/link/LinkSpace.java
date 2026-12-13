package com.adse.open.link;

import java.io.Serializable;
import java.util.Objects;

/* loaded from: classes.dex */
public class LinkSpace implements Serializable {
    private long free;
    private long total;

    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null || getClass() != obj.getClass()) {
            return false;
        }
        LinkSpace linkSpace = (LinkSpace) obj;
        return this.free == linkSpace.free && this.total == linkSpace.total;
    }

    public long getFree() {
        return this.free;
    }

    public long getTotal() {
        return this.total;
    }

    public int hashCode() {
        return Objects.hash(Long.valueOf(this.free), Long.valueOf(this.total));
    }

    public void setFree(long j) {
        this.free = j;
    }

    public void setTotal(long j) {
        this.total = j;
    }

    public String toString() {
        return "LinkSpace{free=" + this.free + ", total=" + this.total + '}';
    }
}
