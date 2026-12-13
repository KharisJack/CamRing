package com.camring.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.camring.R;
import com.camring.bridge.LinkBridge;

import java.util.List;

/**
 * 相机文件列表适配器。
 *
 * <p>item 的实际宽度由 {@link RoundLayoutManager} 在布局阶段按圆弦长下发，
 * 这里只负责内容；不要在这里写死宽度，否则会破坏圆形适配。
 */
public class FileAdapter extends RecyclerView.Adapter<FileAdapter.Holder> {

    public interface OnItemClickListener {
        void onItemClick(LinkBridge.CamFile file);
    }

    private final List<LinkBridge.CamFile> mData;
    private final OnItemClickListener mListener;

    public FileAdapter(List<LinkBridge.CamFile> data, OnItemClickListener listener) {
        mData = data;
        mListener = listener;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_file, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        final LinkBridge.CamFile f = mData.get(position);
        h.name.setText(f.name == null ? "未命名" : f.name);
        h.meta.setText(f.typeText() + " · " + f.sizeText());
        h.badge.setText(f.type == LinkBridge.TYPE_LIVE ? "LIVE" : "");
        h.badge.setVisibility(f.type == LinkBridge.TYPE_LIVE ? View.VISIBLE : View.GONE);
        h.itemView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mListener != null) {
                    mListener.onItemClick(f);
                }
            }
        });
    }

    @Override
    public int getItemCount() {
        return mData == null ? 0 : mData.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView meta;
        final TextView badge;

        Holder(@NonNull View itemView) {
            super(itemView);
            name = itemView.findViewById(R.id.item_name);
            meta = itemView.findViewById(R.id.item_meta);
            badge = itemView.findViewById(R.id.item_badge);
        }
    }
}
