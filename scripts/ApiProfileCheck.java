package com.kern.app;

import android.content.Context;

/** Persistence uses the production profiles and the suite's preferences adapter. */
public final class ApiProfileCheck {
    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        Context beforeUpgrade = new Context();
        App.values.clear();
        String deepseek = "https://api.deepseek.com/v1";
        String moonshot = "https://api.moonshot.cn/v1";
        // Existing releases store only these active fields. Do not require reentry.
        App.values.put(RemoteApi.BASE, "https://api.deepseek.com");
        App.values.put(RemoteApi.KEY, "dummy-deepseek-key");
        App.values.put(RemoteApi.MODEL, "deepseek-chat");
        ApiProfiles.active(beforeUpgrade);
        Context afterUpgrade = new Context();
        ApiProfiles.Config restored = ApiProfiles.load(afterUpgrade, deepseek);
        check(restored.key.equals("dummy-deepseek-key"), "Legacy key lost across upgrade");
        check(restored.model.equals("deepseek-chat"), "Legacy model lost");
        check(ApiProfiles.sameEndpoint(deepseek, "https://API.DEEPSEEK.COM:443/v1/chat/completions/"), "Equivalent endpoint not normalized");
        check(ApiProfiles.load(afterUpgrade, moonshot).key.isEmpty(), "Key leaked across providers");
        ApiProfiles.remember(afterUpgrade, new ApiProfiles.Config(moonshot, "dummy-moonshot-key", "moonshot-test"));
        check(ApiProfiles.active(afterUpgrade).base.equals("https://api.deepseek.com"), "Draft changed active provider");
        ApiProfiles.saveActive(afterUpgrade, new ApiProfiles.Config(moonshot, "dummy-moonshot-key", "moonshot-test"), true);
        check(RemoteApi.enabled(afterUpgrade), "Active setting not persisted");
        check(ApiProfiles.load(new Context(), deepseek).key.equals("dummy-deepseek-key"), "Switching providers erased saved key");
        check(ApiProfiles.load(new Context(), moonshot).key.equals("dummy-moonshot-key"), "Second provider not remembered");
        ApiProfiles.remember(afterUpgrade, new ApiProfiles.Config("https://proxy.invalid/team-a/v1", "dummy-a-key", "a"));
        check(ApiProfiles.load(afterUpgrade, "https://proxy.invalid/team-b/v1").key.isEmpty(), "Custom paths shared credentials");
        ApiProfiles.remember(afterUpgrade, new ApiProfiles.Config(deepseek, "", ""));
        check(ApiProfiles.load(afterUpgrade, deepseek).key.isEmpty(), "Explicit key clearing did not persist");
        for (RemoteApi.ProviderPreset provider : RemoteApi.PROVIDERS) {
            check(RemoteApi.validationError(provider.base, "test-model") == null, "Invalid preset endpoint");
        }
        System.out.println("API profile regression passed: legacy migration, recreation, switching, custom paths and explicit clear");
    }
}
