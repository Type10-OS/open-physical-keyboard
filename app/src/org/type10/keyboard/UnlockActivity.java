// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager.Authenticators;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.UserHandle;

/**
 * Asks for the PIN or fingerprint before an app opens that is protected in the launcher. Android
 * only asks for an app in the foreground, so this is an activity, but one without content.
 */
public class UnlockActivity extends Activity {
    private final CancellationSignal mCancel = new CancellationSignal();

    static Intent intent(Context context, ComponentName app, UserHandle user) {
        return new Intent(context, UnlockActivity.class)
                .putExtra(Intent.EXTRA_COMPONENT_NAME, app)
                .putExtra(Intent.EXTRA_USER, user);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ComponentName app = getIntent().getParcelableExtra(Intent.EXTRA_COMPONENT_NAME,
                ComponentName.class);
        UserHandle user = getIntent().getParcelableExtra(Intent.EXTRA_USER, UserHandle.class);
        new BiometricPrompt.Builder(this)
                .setTitle(getString(R.string.unlock_title))
                .setAllowedAuthenticators(
                        Authenticators.BIOMETRIC_STRONG | Authenticators.DEVICE_CREDENTIAL)
                .build()
                .authenticate(mCancel, getMainExecutor(),
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(
                                    BiometricPrompt.AuthenticationResult result) {
                                Actions.launch(UnlockActivity.this, app, user);
                                finish();
                            }

                            @Override
                            public void onAuthenticationError(int code, CharSequence message) {
                                finish();
                            }
                        });
    }

    @Override
    protected void onDestroy() {
        mCancel.cancel();
        super.onDestroy();
    }
}
