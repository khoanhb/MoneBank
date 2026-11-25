package com.example.monebank.common;

import com.example.monebank.R;
import com.example.monebank.model.UserProfile;
import com.example.monebank.model.ChatReply;
import com.example.monebank.repository.AuthRepository;
import android.os.Bundle;
import androidx.navigation.NavController;

public final class ScreenNavigator {
    private ScreenNavigator() {
    }

    public static boolean allowed(UserProfile profile, int destination) {
        if (profile == null) return false;
        if (destination == R.id.chatFragment) return "CUSTOMER".equals(profile.role);
        if (destination == R.id.profileFragment || destination == R.id.kycFragment) return true;
        if ("OFFICER".equals(profile.role))
            return destination == R.id.officerFragment ||
                    destination == R.id.customerEditorFragment;
        return destination == R.id.homeFragment || destination == R.id.servicesFragment ||
                destination == R.id.mapFragment || destination == R.id.historyFragment || destination == R.id.accountDetailFragment ||
                destination == R.id.transferFragment ||
                destination == R.id.verifyTransactionFragment;
    }

    public static boolean openChatAction(NavController nav, String owner, ChatReply reply) {
        AuthRepository auth = AuthRepository.getInstance();
        AuthRepository.State session = auth.state().getValue();
        if (owner == null || reply == null || !auth.bankCurrent(auth.bankGeneration())
                || !owner.equals(session.profile.uid) || !allowed(session.profile, R.id.chatFragment)
                || nav.getCurrentDestination() == null || nav.getCurrentDestination().getId() != R.id.chatFragment)
            return false;
        Bundle args = new Bundle();
        int destination;
        switch (reply.action) {
            case OPEN_BILLS:
            case OPEN_TOPUP:
                if (reply.period != null) return false;
                args.putBoolean("openTopup", reply.action == ChatReply.Action.OPEN_TOPUP);
                destination = R.id.servicesFragment;
                break;
            case OPEN_HISTORY:
                if (!ChatReply.validPeriod(reply.period)) return false;
                args.putString("historyMonth", reply.period);
                destination = R.id.historyFragment;
                break;
            default: return false;
        }
        if (!allowed(session.profile, destination)) return false;
        nav.navigate(destination, args);
        return true;
    }
}
