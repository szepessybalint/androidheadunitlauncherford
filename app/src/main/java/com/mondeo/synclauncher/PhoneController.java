package com.mondeo.synclauncher;

import android.Manifest;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class PhoneController {
    public static final int REQ_CONTACTS_PERM = 201;

    private static final int TAB_FAV = 0;
    private static final int TAB_RECENT = 1;
    private static final int TAB_CONTACTS = 2;

    private static final int[] AVATAR_COLORS = {
            0xFF3D8BFD, 0xFF30D158, 0xFFFF9F0A, 0xFF7A5AF8,
            0xFF22B8CF, 0xFFE05297, 0xFFFF6B6B, 0xFF5E5CE6
    };

    private static final String[][] KEYPAD_ROWS = {
            {"1", "", "2", "ABC", "3", "DEF"},
            {"4", "GHI", "5", "JKL", "6", "MNO"},
            {"7", "PQRS", "8", "TUV", "9", "WXYZ"},
            {"*", "", "0", "+", "#", ""}
    };

    public static final class ContactItem {
        public final String name;
        public final String number;
        public final String subtitle;
        public final boolean missed;
        public final boolean favorite;
        public final boolean custom;

        public ContactItem(String name, String number, String subtitle, boolean missed, boolean favorite, boolean custom) {
            this.name = name;
            this.number = number;
            this.subtitle = subtitle;
            this.missed = missed;
            this.favorite = favorite;
            this.custom = custom;
        }
    }

    private final MainActivity activity;
    private int activeTab = TAB_RECENT;
    private final List<ContactItem> displayed = new ArrayList<>();
    private BaseAdapter adapter;

    private View btDot;
    private TextView tvBtStatus;
    private TextView segFav;
    private TextView segRecent;
    private TextView segContacts;
    private TextView btnSync;
    private ListView listPhone;
    private TextView tvEmpty;
    private TextView tvDialNumber;
    private LinearLayout keypadContainer;

    public PhoneController(MainActivity activity) {
        this.activity = activity;
    }

    public void bindViews(View root) {
        btDot = root.findViewById(R.id.view_bt_dot);
        tvBtStatus = root.findViewById(R.id.tv_bt_status);
        segFav = root.findViewById(R.id.seg_phone_fav);
        segRecent = root.findViewById(R.id.seg_phone_recent);
        segContacts = root.findViewById(R.id.seg_phone_contacts);
        btnSync = root.findViewById(R.id.btn_phone_sync);
        listPhone = root.findViewById(R.id.list_phone);
        tvEmpty = root.findViewById(R.id.tv_phone_empty);
        tvDialNumber = root.findViewById(R.id.tv_dial_number);
        keypadContainer = root.findViewById(R.id.keypad_container);

        View chipBt = root.findViewById(R.id.chip_bt_status);
        chipBt.setOnClickListener(v -> {
            AppResolver.launchSlotOrPick(activity, Slots.PHONE, activity::refreshDynamicLabels);
        });
        chipBt.setOnLongClickListener(v -> {
            AppPickerDialog.show(activity, Slots.PHONE, activity::refreshDynamicLabels);
            return true;
        });

        segFav.setOnClickListener(v -> switchTab(TAB_FAV));
        segRecent.setOnClickListener(v -> switchTab(TAB_RECENT));
        segContacts.setOnClickListener(v -> switchTab(TAB_CONTACTS));

        root.findViewById(R.id.btn_phone_add).setOnClickListener(v -> showContactDialog(null));

        btnSync.setOnClickListener(v -> activity.requestPermissions(
                new String[]{Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG},
                REQ_CONTACTS_PERM));

        View btnBackspace = root.findViewById(R.id.btn_dial_backspace);
        btnBackspace.setOnClickListener(v -> {
            CharSequence cs = tvDialNumber.getText();
            if (cs != null && cs.length() > 0) {
                tvDialNumber.setText(cs.subSequence(0, cs.length() - 1));
            }
        });
        btnBackspace.setOnLongClickListener(v -> {
            tvDialNumber.setText("");
            return true;
        });

        root.findViewById(R.id.btn_dial_call).setOnClickListener(v -> {
            String num = tvDialNumber.getText().toString().trim();
            if (!num.isEmpty()) {
                placeCall(num, num);
            }
        });

        LayoutInflater inflater = LayoutInflater.from(activity);
        adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return displayed.size();
            }

            @Override
            public Object getItem(int position) {
                return displayed.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = convertView;
                if (v == null) {
                    v = inflater.inflate(R.layout.item_contact_row, parent, false);
                }
                ContactItem item = displayed.get(position);
                TextView tvAv = v.findViewById(R.id.tv_contact_avatar);
                TextView tvName = v.findViewById(R.id.tv_contact_name);
                TextView tvSub = v.findViewById(R.id.tv_contact_sub);
                ImageView ivMissed = v.findViewById(R.id.iv_contact_missed);

                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                bg.setColor(pickColor(item.name));
                tvAv.setBackground(bg);
                tvAv.setText(getInitials(item.name));

                tvName.setText(item.name);
                tvName.setTextColor(activity.getColor(item.missed ? R.color.v2_red : R.color.v2_text));
                ivMissed.setVisibility(item.missed ? View.VISIBLE : View.GONE);
                tvSub.setText(item.subtitle);
                return v;
            }
        };

        listPhone.setAdapter(adapter);
        listPhone.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < displayed.size()) {
                ContactItem item = displayed.get(position);
                placeCall(item.name, item.number);
            }
        });
        listPhone.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < displayed.size()) {
                ContactItem item = displayed.get(position);
                if (item.custom) {
                    showContactDialog(item);
                    return true;
                }
            }
            return false;
        });

        buildKeypad();
        refresh();
    }

    public void buildKeypad() {
        keypadContainer.removeAllViews();
        int keyPx = activity.getResources().getDimensionPixelSize(R.dimen.key_size);
        int gapX = activity.dp(14);
        int gapY = activity.dp(7);

        for (int r = 0; r < KEYPAD_ROWS.length; r++) {
            String[] rowData = KEYPAD_ROWS[r];
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (r < KEYPAD_ROWS.length - 1) {
                rlp.bottomMargin = gapY;
            }
            row.setLayoutParams(rlp);

            for (int c = 0; c < 3; c++) {
                final String digit = rowData[c * 2];
                final String letters = rowData[c * 2 + 1];

                LinearLayout key = new LinearLayout(activity);
                key.setOrientation(LinearLayout.VERTICAL);
                key.setGravity(Gravity.CENTER);
                key.setClickable(true);
                key.setFocusable(true);
                key.setBackgroundResource(R.drawable.v2_round_key);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(keyPx, keyPx);
                if (c < 2) {
                    klp.rightMargin = gapX;
                }
                key.setLayoutParams(klp);

                TextView tvD = new TextView(activity);
                tvD.setText(digit);
                tvD.setTextSize(20f);
                tvD.setIncludeFontPadding(false);
                tvD.setTextColor(activity.getColor(R.color.v2_text));

                key.addView(tvD);

                if (!letters.isEmpty()) {
                    TextView tvL = new TextView(activity);
                    tvL.setText(letters);
                    tvL.setTextSize(8.5f);
                    tvL.setIncludeFontPadding(false);
                    tvL.setTextColor(activity.getColor(R.color.v2_text_sec));
                    key.addView(tvL);
                }

                key.setOnClickListener(v -> {
                    String cur = tvDialNumber.getText().toString();
                    if (cur.length() < 20) {
                        tvDialNumber.setText(cur + digit);
                    }
                });

                if ("0".equals(digit)) {
                    key.setOnLongClickListener(v -> {
                        String cur = tvDialNumber.getText().toString();
                        if (cur.length() < 20) {
                            tvDialNumber.setText(cur + "+");
                        }
                        return true;
                    });
                }

                row.addView(key);
            }
            keypadContainer.addView(row);
        }
    }

    private void switchTab(int tab) {
        activeTab = tab;
        segFav.setBackgroundResource(tab == TAB_FAV ? R.drawable.v2_seg_item_active : 0);
        segFav.setTextColor(activity.getColor(tab == TAB_FAV ? R.color.v2_text : R.color.v2_text_sec));
        segRecent.setBackgroundResource(tab == TAB_RECENT ? R.drawable.v2_seg_item_active : 0);
        segRecent.setTextColor(activity.getColor(tab == TAB_RECENT ? R.color.v2_text : R.color.v2_text_sec));
        segContacts.setBackgroundResource(tab == TAB_CONTACTS ? R.drawable.v2_seg_item_active : 0);
        segContacts.setTextColor(activity.getColor(tab == TAB_CONTACTS ? R.color.v2_text : R.color.v2_text_sec));
        refresh();
    }

    public boolean isBluetoothEnabled() {
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            return ba != null && ba.isEnabled();
        } catch (SecurityException ignored) {
            return true;
        }
    }

    public void refresh() {
        boolean btOn = isBluetoothEnabled();
        btDot.setBackgroundResource(btOn ? R.drawable.v2_dot_green : R.drawable.v2_dot_gray);
        tvBtStatus.setText(btOn ? R.string.phone_bt_connected : R.string.phone_bt_disconnected);

        boolean hasContactsPerm = activity.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                == PackageManager.PERMISSION_GRANTED;
        boolean hasCallLogPerm = activity.checkSelfPermission(Manifest.permission.READ_CALL_LOG)
                == PackageManager.PERMISSION_GRANTED;
        btnSync.setVisibility((!hasContactsPerm && activeTab != TAB_RECENT) || (!hasCallLogPerm && activeTab == TAB_RECENT)
                ? View.VISIBLE : View.GONE);

        displayed.clear();
        List<ContactItem> custom = loadCustomContacts();

        if (activeTab == TAB_FAV) {
            for (ContactItem c : custom) {
                if (c.favorite) {
                    displayed.add(c);
                }
            }
        } else if (activeTab == TAB_CONTACTS) {
            displayed.addAll(custom);
            if (hasContactsPerm) {
                displayed.addAll(loadSystemContacts());
            }
            Collator col = Collator.getInstance(new Locale("hu", "HU"));
            col.setStrength(Collator.PRIMARY);
            Collections.sort(displayed, (a, b) -> col.compare(a.name, b.name));
        } else {
            displayed.addAll(loadRecents());
            if (hasCallLogPerm) {
                displayed.addAll(loadSystemCallLog());
            }
        }

        adapter.notifyDataSetChanged();
        tvEmpty.setVisibility(displayed.isEmpty() ? View.VISIBLE : View.GONE);
        listPhone.setVisibility(displayed.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void placeCall(String name, String number) {
        saveRecent(name, number);
        Uri uri = Uri.parse("tel:" + Uri.encode(number));

        if (activity.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            Intent call = new Intent(Intent.ACTION_CALL, uri);
            try {
                activity.startActivity(call);
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
            }
        }

        Intent dial = new Intent(Intent.ACTION_DIAL, uri);
        try {
            activity.startActivity(dial);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, R.string.phone_open_bt_hint, Toast.LENGTH_SHORT).show();
            AppResolver.launchSlotOrPick(activity, Slots.PHONE, activity::refreshDynamicLabels);
        }
        refresh();
    }

    private void showContactDialog(ContactItem existing) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = activity.dp(16);
        box.setPadding(p, p, p, p);

        EditText etName = new EditText(activity);
        etName.setHint(R.string.phone_contact_name_hint);
        etName.setTextColor(activity.getColor(R.color.v2_text));
        etName.setHintTextColor(activity.getColor(R.color.v2_text_sec));
        if (existing != null) etName.setText(existing.name);

        EditText etNum = new EditText(activity);
        etNum.setHint(R.string.phone_contact_num_hint);
        etNum.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        etNum.setTextColor(activity.getColor(R.color.v2_text));
        etNum.setHintTextColor(activity.getColor(R.color.v2_text_sec));
        if (existing != null) etNum.setText(existing.number);

        CheckBox cbFav = new CheckBox(activity);
        cbFav.setText(R.string.phone_contact_fav);
        cbFav.setTextColor(activity.getColor(R.color.v2_text));
        cbFav.setChecked(existing == null || existing.favorite);

        box.addView(etName);
        box.addView(etNum);
        box.addView(cbFav);

        AlertDialog.Builder b = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(existing == null ? R.string.phone_add_contact : R.string.phone_edit_contact)
                .setView(box)
                .setPositiveButton(R.string.phone_save, (d, w) -> {
                    String n = etName.getText().toString().trim();
                    String num = etNum.getText().toString().trim();
                    if (n.isEmpty() || num.isEmpty()) {
                        return;
                    }
                    List<ContactItem> list = loadCustomContacts();
                    if (existing != null) {
                        for (int i = 0; i < list.size(); i++) {
                            if (list.get(i).name.equals(existing.name) && list.get(i).number.equals(existing.number)) {
                                list.remove(i);
                                break;
                            }
                        }
                    }
                    list.add(new ContactItem(n, num, num, false, cbFav.isChecked(), true));
                    saveCustomContacts(list);
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null);

        if (existing != null) {
            b.setNeutralButton(R.string.phone_delete, (d, w) -> {
                List<ContactItem> list = loadCustomContacts();
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i).name.equals(existing.name) && list.get(i).number.equals(existing.number)) {
                        list.remove(i);
                        break;
                    }
                }
                saveCustomContacts(list);
                refresh();
            });
        }
        b.show();
    }

    private List<ContactItem> loadCustomContacts() {
        List<ContactItem> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(Prefs.getCustomContactsJson(activity));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("name", "");
                String num = o.optString("number", "");
                boolean fav = o.optBoolean("fav", false);
                if (!name.isEmpty() && !num.isEmpty()) {
                    out.add(new ContactItem(name, num, num, false, fav, true));
                }
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private void saveCustomContacts(List<ContactItem> list) {
        JSONArray arr = new JSONArray();
        for (ContactItem c : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("name", c.name);
                o.put("number", c.number);
                o.put("fav", c.favorite);
                arr.put(o);
            } catch (JSONException ignored) {
            }
        }
        Prefs.setCustomContactsJson(activity, arr.toString());
    }

    private List<ContactItem> loadRecents() {
        List<ContactItem> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(Prefs.getRecentsJson(activity));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("name", "");
                String num = o.optString("number", "");
                String time = o.optString("time", "");
                if (!num.isEmpty()) {
                    out.add(new ContactItem(name.isEmpty() ? num : name, num, time, false, false, false));
                }
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private void saveRecent(String name, String number) {
        String timeStr = new SimpleDateFormat("MMM d. HH:mm", new Locale("hu", "HU")).format(new Date());
        JSONArray arr = new JSONArray();
        JSONObject first = new JSONObject();
        try {
            first.put("name", name);
            first.put("number", number);
            first.put("time", timeStr);
            arr.put(first);

            JSONArray old = new JSONArray(Prefs.getRecentsJson(activity));
            for (int i = 0; i < old.length() && arr.length() < 15; i++) {
                JSONObject o = old.optJSONObject(i);
                if (o != null && !number.equals(o.optString("number"))) {
                    arr.put(o);
                }
            }
        } catch (JSONException ignored) {
        }
        Prefs.setRecentsJson(activity, arr.toString());
    }

    private List<ContactItem> loadSystemContacts() {
        List<ContactItem> out = new ArrayList<>();
        try (Cursor c = activity.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                },
                null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
            if (c != null) {
                int iName = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
                int iNum = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);
                while (c.moveToNext() && out.size() < 100) {
                    String name = iName >= 0 ? c.getString(iName) : "";
                    String num = iNum >= 0 ? c.getString(iNum) : "";
                    if (name != null && !name.isEmpty() && num != null && !num.isEmpty()) {
                        out.add(new ContactItem(name, num, num, false, false, false));
                    }
                }
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
        return out;
    }

    private List<ContactItem> loadSystemCallLog() {
        List<ContactItem> out = new ArrayList<>();
        SimpleDateFormat fmt = new SimpleDateFormat("MMM d. HH:mm", new Locale("hu", "HU"));
        try (Cursor c = activity.getContentResolver().query(
                CallLog.Calls.CONTENT_URI,
                new String[]{
                        CallLog.Calls.CACHED_NAME,
                        CallLog.Calls.NUMBER,
                        CallLog.Calls.TYPE,
                        CallLog.Calls.DATE
                },
                null, null,
                CallLog.Calls.DATE + " DESC")) {
            if (c != null) {
                int iName = c.getColumnIndex(CallLog.Calls.CACHED_NAME);
                int iNum = c.getColumnIndex(CallLog.Calls.NUMBER);
                int iType = c.getColumnIndex(CallLog.Calls.TYPE);
                int iDate = c.getColumnIndex(CallLog.Calls.DATE);
                while (c.moveToNext() && out.size() < 30) {
                    String num = iNum >= 0 ? c.getString(iNum) : "";
                    String name = iName >= 0 ? c.getString(iName) : "";
                    int type = iType >= 0 ? c.getInt(iType) : 0;
                    long date = iDate >= 0 ? c.getLong(iDate) : 0L;
                    if (num == null || num.isEmpty()) continue;
                    boolean missed = (type == CallLog.Calls.MISSED_TYPE);
                    String sub = (missed ? "nem fogadott · " : "") + (date > 0 ? fmt.format(new Date(date)) : num);
                    out.add(new ContactItem((name != null && !name.isEmpty()) ? name : num, num, sub, missed, false, false));
                }
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
        return out;
    }

    private static String getInitials(String name) {
        if (name == null || name.trim().isEmpty()) return "?";
        String trimmed = name.trim();
        if (Character.isDigit(trimmed.charAt(0)) || trimmed.charAt(0) == '+') return "#";
        String[] parts = trimmed.split("\\s+");
        if (parts.length >= 2) {
            return ("" + parts[0].charAt(0) + parts[1].charAt(0)).toUpperCase(Locale.ROOT);
        }
        return trimmed.substring(0, Math.min(2, trimmed.length())).toUpperCase(Locale.ROOT);
    }

    private static int pickColor(String name) {
        int h = Math.abs((name != null ? name : "").hashCode());
        return AVATAR_COLORS[h % AVATAR_COLORS.length];
    }
}
