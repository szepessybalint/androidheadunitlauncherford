package com.mondeo.synclauncher;

import android.app.AlertDialog;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public final class AppPickerDialog {
    private AppPickerDialog() {
    }

    public static void show(Context context, String slotKey, Runnable onSaved) {
        Slots.SlotDef def = Slots.byKey(slotKey);
        String slotTitle = def != null ? context.getString(def.titleRes) : slotKey;
        List<AppResolver.AppEntry> apps = new ArrayList<>(AppResolver.getInstalledApps(context));

        String autoLabel = context.getString(R.string.picker_auto);
        LayoutInflater inflater = LayoutInflater.from(context);

        BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return apps.size() + 1;
            }

            @Override
            public Object getItem(int position) {
                return position == 0 ? null : apps.get(position - 1);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = convertView;
                if (v == null) {
                    v = inflater.inflate(R.layout.item_app_picker, parent, false);
                }
                ImageView iv = v.findViewById(R.id.iv_picker_icon);
                TextView tv = v.findViewById(R.id.tv_picker_label);
                if (position == 0) {
                    iv.setImageResource(R.drawable.ic_settings);
                    iv.setColorFilter(context.getColor(R.color.v2_accent));
                    tv.setText(autoLabel);
                    tv.setTextColor(context.getColor(R.color.v2_accent));
                } else {
                    AppResolver.AppEntry entry = apps.get(position - 1);
                    iv.clearColorFilter();
                    iv.setImageDrawable(entry.icon);
                    tv.setText(entry.label);
                    tv.setTextColor(context.getColor(R.color.v2_text));
                }
                return v;
            }
        };

        AlertDialog.Builder builder = new AlertDialog.Builder(
                context, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle(context.getString(R.string.picker_title_format, slotTitle));
        builder.setAdapter(adapter, (dialog, which) -> {
            if (which == 0) {
                Prefs.setSlotComponent(context, slotKey, null);
            } else {
                AppResolver.AppEntry entry = apps.get(which - 1);
                Prefs.setSlotComponent(context, slotKey, entry.component.flattenToString());
            }
            if (onSaved != null) {
                onSaved.run();
            }
        });
        builder.setNegativeButton(android.R.string.cancel, null);
        builder.show();
    }
}
