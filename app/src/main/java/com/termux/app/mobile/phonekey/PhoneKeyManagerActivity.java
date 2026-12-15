package com.termux.app.mobile.phonekey;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.runtime.PhoneSshAuthorizer;
import com.termux.app.mobile.runtime.RuntimeProvisioner;
import com.termux.shared.android.UserUtils;
import com.termux.app.mobile.ui.RelayUi;
import com.termux.app.mobile.ui.RelayScreens;

import java.util.List;
import java.util.UUID;

public final class PhoneKeyManagerActivity extends AppCompatActivity {

    private ManagedPhoneKeyRepository repository;
    private PhoneSshAuthorizer authorizer;
    private Spinner spinner;
    private TextView status;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        RelayUi.prepare(this);
        setContentView(RelayScreens.phoneKeys(this));
        repository = new ManagedPhoneKeyRepository(this);
        authorizer = new PhoneSshAuthorizer();
        spinner = findViewById(R.id.phone_key_spinner);
        status = findViewById(R.id.phone_key_status);
        findViewById(R.id.phone_key_add).setOnClickListener(view -> showKeyDialog(null));
        findViewById(R.id.phone_key_edit).setOnClickListener(view -> showKeyDialog(repository.selected()));
        findViewById(R.id.phone_key_delete).setOnClickListener(view -> confirmDelete());
        findViewById(R.id.phone_key_copy_command).setOnClickListener(view -> copyLoginCommand());
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, android.view.View view, int position, long id) {
                Object selected = parent.getItemAtPosition(position);
                if (selected instanceof ManagedPhoneKey) repository.select(((ManagedPhoneKey) selected).getId());
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        render();
    }

    private void render() {
        List<ManagedPhoneKey> keys = repository.list();
        ArrayAdapter<ManagedPhoneKey> adapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, keys);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        ManagedPhoneKey selected = repository.selected();
        if (selected != null) {
            for (int index = 0; index < keys.size(); index++) {
                if (keys.get(index).getId().equals(selected.getId())) {
                    spinner.setSelection(index, false);
                    break;
                }
            }
        }
        boolean hasKey = selected != null;
        if (!hasKey) status.setText("尚未授权任何设备。添加电脑的公钥后，即可通过 Relay 登录此手机。");
        findViewById(R.id.phone_key_edit).setEnabled(hasKey);
        findViewById(R.id.phone_key_delete).setEnabled(hasKey);
        findViewById(R.id.phone_key_copy_command).setEnabled(hasKey);
    }

    private void showKeyDialog(ManagedPhoneKey existing) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, 0, padding, 0);
        EditText name = RelayUi.field(this, "例如 工作电脑", existing == null ? "" : existing.getName());
        EditText publicKey = RelayUi.field(this, getString(R.string.mobile_relay_public_key_hint), existing == null ? "" : existing.getPublicKey());
        publicKey.setSingleLine(false);
        publicKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        publicKey.setMinLines(4);
        publicKey.setText(existing == null ? "" : existing.getPublicKey());
        name.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        publicKey.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        RelayUi.label(form, "设备名称", name);
        RelayUi.label(form, "SSH 公钥", publicKey);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(existing == null ? R.string.mobile_relay_phone_key_add : R.string.mobile_relay_phone_key_edit)
            .setView(form)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mobile_relay_shortcut_save, null).create();
        RelayUi.sheet(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                try {
                    String id = existing == null ? UUID.randomUUID().toString() : existing.getId();
                    ManagedPhoneKey key = new ManagedPhoneKey(id, name.getText().toString(), publicKey.getText().toString());
                    repository.save(key);
                    repository.select(key.getId());
                    authorizer.sync(repository.list());
                    status.setText(R.string.mobile_relay_key_authorized);
                    render();
                    dialog.dismiss();
                } catch (RuntimeException invalid) {
                    publicKey.setError(getString(R.string.mobile_relay_key_invalid));
                }
            });
    }

    private void confirmDelete() {
        ManagedPhoneKey selected = repository.selected();
        if (selected == null) return;
        new AlertDialog.Builder(this)
            .setMessage(getString(R.string.mobile_relay_phone_key_delete_confirm, selected.getName()))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.mobile_relay_phone_key_delete, (dialog, which) -> {
                repository.delete(selected.getId());
                authorizer.sync(repository.list());
                status.setText(R.string.mobile_relay_phone_key_deleted);
                render();
            }).show();
    }

    private void copyLoginCommand() {
        ManagedPhoneKey selected = repository.selected();
        if (selected == null) return;
        OnboardingState state = new OnboardingStateRepository(this).load();
        int uid = Process.myUid();
        String phoneUser = UserUtils.getNameForUidFromLibcore(uid);
        if (phoneUser == null) {
            int appId = uid % 100000;
            phoneUser = appId >= 10000 ? "u0_a" + (appId - 10000) : String.valueOf(uid);
        }
        int allocatedPort = new RuntimeProvisioner(this).getActiveAllocatedPort();
        final String command;
        try {
            command = PhoneLoginCommand.create(state.getAccount(), allocatedPort, phoneUser);
        } catch (IllegalStateException unallocated) {
            status.setText(R.string.mobile_relay_port_not_allocated);
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(selected.getName() + " → " + getString(R.string.application_name), command));
        status.setText(R.string.mobile_relay_phone_command_copied);
    }
}
