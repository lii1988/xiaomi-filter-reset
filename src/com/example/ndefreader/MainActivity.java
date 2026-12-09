package com.example.ndefreader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.nfc.FormatException;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.nfc.tech.NfcA;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class MainActivity extends Activity {
    private static final int FLAGS = NfcAdapter.FLAG_READER_NFC_A
            | NfcAdapter.FLAG_READER_NFC_B | NfcAdapter.FLAG_READER_NFC_F
            | NfcAdapter.FLAG_READER_NFC_V | NfcAdapter.FLAG_READER_NFC_BARCODE;

    private static final class ScanSession {
        final AtomicReference<NdefMessage> pendingWrite = new AtomicReference<>();
        final AtomicBoolean pendingFilterReset = new AtomicBoolean(false);
    }

    private NfcAdapter adapter;
    private ScanSession session;
    private TextView status;
    private TextView result;
    private EditText input;
    private Button writeButton;
    private Button cancelButton;
    private Button settingsButton;
    private Button filterResetButton;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        adapter = NfcAdapter.getDefaultAdapter(this);

        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        scroll.addView(layout);

        layout.addView(label("NFC 读写工具", 26));
        status = label("", 16);
        layout.addView(status);
        settingsButton = button(layout, "打开 NFC 设置",
                () -> startActivity(new Intent(Settings.ACTION_NFC_SETTINGS)));

        input = new EditText(this);
        input.setHint("输入要写入标签的文本");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(5);
        layout.addView(input);
        writeButton = button(layout, "准备写入文本", this::confirmWrite);

        filterResetButton = button(layout, "重置小米滤芯计数", this::confirmFilterReset);

        cancelButton = button(layout, "取消写入", () -> {
            if (session != null) {
                session.pendingWrite.set(null);
                session.pendingFilterReset.set(false);
                showReading();
            }
        });

        result = label("", 16);
        result.setTextIsSelectable(true);
        layout.addView(result);
        layout.setFocusableInTouchMode(true);
        setContentView(scroll);
        layout.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean available = adapter != null && adapter.isEnabled();
        writeButton.setEnabled(available);
        filterResetButton.setEnabled(available);
        settingsButton.setVisibility(adapter != null && !available ? View.VISIBLE : View.GONE);
        if (!available) {
            cancelButton.setVisibility(View.GONE);
            status.setText(adapter == null ? "此手机不支持 NFC。" : "请先开启手机 NFC。");
            return;
        }
        ScanSession activeSession = new ScanSession();
        session = activeSession;
        showReading();
        adapter.enableReaderMode(this, tag -> scan(activeSession, tag), FLAGS, null);
    }

    @Override
    protected void onPause() {
        if (session != null) {
            session.pendingWrite.set(null);
            session.pendingFilterReset.set(false);
            session = null;
            adapter.disableReaderMode(this);
        }
        super.onPause();
    }

    private void confirmWrite() {
        String text = input.getText().toString();
        if (text.isEmpty()) {
            input.setError("请先输入文本。");
            return;
        }
        NdefMessage message = new NdefMessage(NdefRecord.createTextRecord("zh", text));
        new AlertDialog.Builder(this)
                .setTitle("准备写入下一张标签？")
                .setMessage("会用这段文本覆盖该标签原有的全部 NDEF 记录。")
                .setNegativeButton("取消", null)
                .setPositiveButton("准备写入", (dialog, which) -> {
                    if (session != null) {
                        session.pendingWrite.set(message);
                        status.setText("等待写入：移开标签，再贴近要写入的一张标签。");
                        writeButton.setEnabled(false);
                        filterResetButton.setEnabled(false);
                        cancelButton.setVisibility(View.VISIBLE);
                    }
                })
                .show();
    }

    private void confirmFilterReset() {
        new AlertDialog.Builder(this)
                .setTitle("重置小米滤芯计数？")
                .setMessage("将滤芯底部 NFC 贴片贴近手机。\n\n"
                        + "此操作会读取标签 UID，用 SHA-1 算法推算密码，"
                        + "认证后将第 8 页的用量计数清零，使净化器显示 100%。\n\n"
                        + "仅适用于使用 NTAG213 标签的小米滤芯。"
                        + "计数清零不会让滤材变干净。")
                .setNegativeButton("取消", null)
                .setPositiveButton("准备重置", (dialog, which) -> {
                    if (session != null) {
                        session.pendingFilterReset.set(true);
                        status.setText("等待重置：将滤芯 NFC 贴片贴近手机背面。");
                        writeButton.setEnabled(false);
                        filterResetButton.setEnabled(false);
                        cancelButton.setVisibility(View.VISIBLE);
                    }
                })
                .show();
    }

    private void showReading() {
        status.setText("只读扫描：将 NFC 标签贴近手机背面。");
        writeButton.setEnabled(true);
        filterResetButton.setEnabled(true);
        cancelButton.setVisibility(View.GONE);
    }

    private void scan(ScanSession activeSession, Tag tag) {
        boolean doFilterReset = activeSession.pendingFilterReset.getAndSet(false);
        NdefMessage toWrite = doFilterReset ? null : activeSession.pendingWrite.getAndSet(null);
        String details = describeTag(tag);
        String outcome;

        if (doFilterReset) {
            outcome = performFilterReset(tag);
        } else {
            try {
                Ndef ndef = Ndef.get(tag);
                if (ndef == null) {
                    if (toWrite != null) {
                        throw new IllegalStateException("此标签未提供 Android 可访问的 NDEF 区域。");
                    }
                    outcome = "未检测到 Android 可访问的 NDEF 内容。";
                } else {
                    try (Ndef connected = ndef) {
                        connected.connect();
                        if (toWrite == null) {
                            outcome = describeMessage(connected.getNdefMessage());
                        } else {
                            writeAndVerify(connected, toWrite);
                            outcome = "写入成功，已读回验证。\n" + describeMessage(toWrite);
                        }
                    }
                }
            } catch (IOException | FormatException | IllegalStateException | SecurityException error) {
                String prefix = toWrite == null ? "读取失败：" : "写入未确认，请先重新读取标签确认内容：";
                outcome = prefix + error.getClass().getSimpleName()
                        + (error.getMessage() == null ? "" : "：" + error.getMessage());
            }
        }

        String display = details + "\n\n" + outcome;
        runOnUiThread(() -> {
            if (session != activeSession) {
                return;
            }
            result.setText(display);
            if (activeSession.pendingWrite.get() == null
                    && !activeSession.pendingFilterReset.get()) {
                showReading();
            }
        });
    }

    // --- 小米滤芯重置 ---

    /**
     * 从 7 字节 UID 推算 NTAG213 密码。
     * 算法：SHA-1(UID)，取摘要中 h[0] 为索引基，
     * 密码 4 字节分别在 (h[0]+0)%20、(h[0]+5)%20、(h[0]+13)%20、(h[0]+17)%20。
     */
    private static byte[] derivePassword(byte[] uid) {
        if (uid.length != 7) {
            throw new IllegalArgumentException("UID 长度应为 7 字节，实际为 " + uid.length);
        }
        byte[] hash;
        try {
            hash = MessageDigest.getInstance("SHA-1").digest(uid);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-1 不可用", e);
        }
        int base = hash[0] & 0xFF;
        int[] offsets = {0, 5, 13, 17};
        byte[] password = new byte[4];
        for (int i = 0; i < 4; i++) {
            password[i] = hash[(base + offsets[i]) % 20];
        }
        return password;
    }

    /**
     * 执行滤芯重置：认证 → 写零 → 读回验证。
     * 通过 NfcA 发送原始 NTAG213 命令。
     */
    private static String performFilterReset(Tag tag) {
        NfcA nfcA = NfcA.get(tag);
        if (nfcA == null) {
            return "重置失败：此标签不支持 NfcA（ISO 14443-3A）。";
        }
        byte[] uid = tag.getId();
        if (uid.length != 7) {
            return "重置失败：UID 长度为 " + uid.length + " 字节，不是预期的 7 字节。";
        }

        byte[] password = derivePassword(uid);
        String pwdHex = toHex(password);

        try {
            nfcA.connect();
            try {
                nfcA.setTimeout(2000);

                // PWD_AUTH (0x1B) + 4 字节密码
                byte[] authCmd = new byte[5];
                authCmd[0] = 0x1B;
                System.arraycopy(password, 0, authCmd, 1, 4);
                byte[] authResp = nfcA.transceive(authCmd);
                if (authResp == null || authResp.length < 2) {
                    return "重置失败：密码认证无响应。\n密码：" + pwdHex;
                }

                // READ page 8 (0x30, 0x08) — 读取当前计数
                byte[] readCmd = {0x30, 0x08};
                byte[] beforeData = nfcA.transceive(readCmd);
                String beforeHex = beforeData != null && beforeData.length >= 4
                        ? toHex(Arrays.copyOf(beforeData, 4)) : "无法读取";

                // WRITE page 8 (0xA2, 0x08, 0x00, 0x00, 0x00, 0x00)
                byte[] writeCmd = {(byte) 0xA2, 0x08, 0x00, 0x00, 0x00, 0x00};
                nfcA.transceive(writeCmd);

                // READ page 8 — 读回验证
                byte[] afterData = nfcA.transceive(readCmd);
                if (afterData == null || afterData.length < 4) {
                    return "重置后无法读回第 8 页。请重新扫描确认。\n密码：" + pwdHex;
                }
                String afterHex = toHex(Arrays.copyOf(afterData, 4));
                boolean success = afterData[0] == 0 && afterData[1] == 0
                        && afterData[2] == 0 && afterData[3] == 0;

                StringBuilder sb = new StringBuilder();
                sb.append(success ? "✅ 重置成功！滤芯计数已清零。" : "⚠ 写入后第 8 页不为零。");
                sb.append("\n\n密码：").append(pwdHex);
                sb.append("\n重置前：").append(beforeHex);
                sb.append("\n重置后：").append(afterHex);
                if (success) {
                    sb.append("\n\n将滤芯装回净化器，寿命应显示为 100%。");
                }
                return sb.toString();
            } finally {
                nfcA.close();
            }
        } catch (IOException e) {
            return "重置失败：" + e.getClass().getSimpleName()
                    + (e.getMessage() != null ? "：" + e.getMessage() : "")
                    + "\n密码：" + pwdHex
                    + "\n\n可能原因：标签移开过早、不是小米 NTAG213 滤芯、或密码不匹配。";
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02X", b & 0xFF));
        }
        return sb.toString();
    }

    // --- NDEF 读写 ---

    private static void writeAndVerify(Ndef ndef, NdefMessage message)
            throws IOException, FormatException {
        if (!ndef.isWritable()) {
            throw new IllegalStateException("标签为只读。");
        }
        byte[] expected = message.toByteArray();
        if (expected.length > ndef.getMaxSize()) {
            throw new IllegalStateException("标签容量不足：需要 " + expected.length
                    + " 字节，可用 " + ndef.getMaxSize() + " 字节。");
        }
        ndef.writeNdefMessage(message);
        NdefMessage actual = ndef.getNdefMessage();
        if (actual == null || !Arrays.equals(expected, actual.toByteArray())) {
            throw new IOException("标签读回内容与写入内容不一致。");
        }
    }

    private static String describeTag(Tag tag) {
        StringBuilder uid = new StringBuilder();
        for (byte value : tag.getId()) {
            if (uid.length() != 0) {
                uid.append(':');
            }
            uid.append(String.format(Locale.ROOT, "%02X", value & 0xFF));
        }
        StringBuilder display = new StringBuilder("UID：")
                .append(uid.length() == 0 ? "未提供" : uid)
                .append("\n技术类型：");
        for (String technology : tag.getTechList()) {
            display.append("\n").append(technology.substring(technology.lastIndexOf('.') + 1));
        }
        return display.toString();
    }

    private static String describeMessage(NdefMessage message) throws FormatException {
        if (message == null) {
            return "标签没有 NDEF 消息。";
        }
        StringBuilder description = new StringBuilder("NDEF 记录：");
        for (NdefRecord record : message.getRecords()) {
            byte[] data = record.getPayload();
            description.append("\n• ");
            if (record.getTnf() == NdefRecord.TNF_WELL_KNOWN
                    && Arrays.equals(record.getType(), NdefRecord.RTD_TEXT)) {
                int start = data.length == 0 ? 1 : 1 + (data[0] & 0x3F);
                if (start > data.length) {
                    throw new FormatException("NDEF 文本记录的语言字段长度无效。");
                }
                description.append(new String(data, start, data.length - start,
                        (data[0] & 0x80) == 0 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16));
                continue;
            }
            Uri uri = record.toUri();
            if (uri != null) {
                description.append(uri);
                continue;
            }
            description.append("类型 ").append(record.getTnf())
                    .append("，数据 ").append(data.length).append(" 字节");
        }
        return description.toString();
    }

    private TextView label(String text, int sp) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sp);
        return view;
    }

    private Button button(LinearLayout layout, String text, Runnable click) {
        Button view = new Button(this);
        view.setText(text);
        view.setOnClickListener(v -> click.run());
        layout.addView(view);
        return view;
    }
}
