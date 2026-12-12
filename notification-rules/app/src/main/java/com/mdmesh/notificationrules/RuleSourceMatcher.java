package com.mdmesh.notificationrules;

final class RuleSourceMatcher {
    private RuleSourceMatcher() { }

    static boolean matches(String sourcePackage, String notificationPackage) {
        return sourcePackage == null || sourcePackage.isEmpty() || sourcePackage.equals(notificationPackage);
    }
}
