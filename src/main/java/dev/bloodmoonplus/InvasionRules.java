package dev.bloodmoonplus;

final class InvasionRules {
    private InvasionRules() {}
    static int phase(int wave) { return wave <= 0 ? 0 : 1 + (wave - 1) % 30; }
    static double multiplier(int wave, double growth, double cap) {
        return 1 + Math.min(Math.max(0, cap), Math.max(0, growth) * (Math.max(0, wave - 1) / 30));
    }
    static int budget(int limit, double tps) {
        return Math.max(1, Math.min(64, limit) / (tps < 16 ? 4 : tps < 18 ? 2 : 1));
    }
    static boolean night(long time) { return time >= 13000 && time < 23000; }
    static long credit(long previous, long now) {
        return previous <= 0 ? 0 : Math.clamp(now - previous, 0L, 2000L);
    }
    static int streak(long previous, long won, int count) {
        return previous >= 0 && won == previous ? 1 + Math.clamp(count, 0, 999999) : 1;
    }
    static boolean canSpend(int balance, int price) { return price > 0 && balance >= price; }
}
