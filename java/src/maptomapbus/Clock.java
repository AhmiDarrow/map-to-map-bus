package maptomapbus;

import java.lang.reflect.Method;

/**
 * Moves the game clock forward by a trip's length, the way GameTime.update()
 * does it: time of day advances, "nights survived" counts each 7:00 passed,
 * and every midnight runs the game's own advanceOneDay() (day, month and year
 * roll over, EveryDays fires). Steps are at most an hour so no 7:00 is missed.
 * The player's own hours survived grow by the same amount. Single player.
 */
final class Clock {
    private Clock() {}

    static void advance(double hours) throws Exception {
        if (hours <= 0 || Game.isMultiplayer()) {
            return;
        }
        Object gt = Game.callStatic("zombie.GameTime", "getInstance", new Class<?>[0]);
        Method getTod = gt.getClass().getMethod("getTimeOfDay");
        Method setTod = gt.getClass().getMethod("setTimeOfDay", float.class);
        Method getNights = gt.getClass().getMethod("getNightsSurvived");
        Method setNights = gt.getClass().getMethod("setNightsSurvived", int.class);
        Method nextDay = gt.getClass().getDeclaredMethod("advanceOneDay");
        nextDay.setAccessible(true);
        double left = hours;
        int days = 0;
        while (left > 1e-6) {
            double step = Math.min(1.0, left);
            float last = (Float) getTod.invoke(gt);
            float now = (float) (last + step);
            if (last <= 7.0f && now > 7.0f) {
                setNights.invoke(gt, (Integer) getNights.invoke(gt) + 1);
            }
            if (now >= 24.0f) {
                now -= 24.0f;
                setTod.invoke(gt, now);
                nextDay.invoke(gt);
                days++;
                if (now > 7.0f) {
                    setNights.invoke(gt, (Integer) getNights.invoke(gt) + 1);
                }
            } else {
                setTod.invoke(gt, now);
            }
            left -= step;
        }
        Object players = Game.getStatic("zombie.characters.IsoPlayer", "players");
        if (players instanceof Object[]) {
            for (Object p : (Object[]) players) {
                if (p == null) continue;
                Method get = p.getClass().getMethod("getHoursSurvived");
                Method set = p.getClass().getMethod("setHoursSurvived", double.class);
                set.invoke(p, (Double) get.invoke(p) + hours);
            }
        }
        Log.info(String.format("clock moved %.1f h for the ride (%d midnight%s)", hours, days, days == 1 ? "" : "s"));
    }
}
