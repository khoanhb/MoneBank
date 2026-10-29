package com.example.monebank.common;

import com.example.monebank.R;
import com.example.monebank.model.UserProfile;

public final class ScreenNavigator {
    private ScreenNavigator() {
    }

    public static boolean allowed(UserProfile profile, int destination) {
        if (profile == null) return false;
        if (destination == R.id.profileFragment) return true;
        if ("OFFICER".equals(profile.role))
            return destination == R.id.officerFragment ||
                    destination == R.id.customerEditorFragment;
        return destination == R.id.homeFragment || destination == R.id.servicesFragment ||
                destination == R.id.historyFragment || destination == R.id.accountDetailFragment ||
                destination == R.id.transferFragment ||
                destination == R.id.verifyTransactionFragment;
    }
}
