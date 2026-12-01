package dev.gyrokr.vectorhook;

import java.lang.reflect.Field;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public class GyroKrModule extends XposedModule {

    private static final String TAG = "OplusGyroKR";
    private static final String GAME_SPACE = "com.oplus.games";
    private static final String COSA = "com.oplus.cosa";
    private static final String TARGET_GAME = "com.pubg.krmobile";

    private static final int LOG_INFO = 4;
    private static final int LOG_ERROR = 6;

    // Adapters passed to PerfTouchSettingFragment.K(eya).
    private final Map<Object, Boolean> hyperResponseTargetAdapters = new WeakHashMap<>();

    public GyroKrModule() {
        super();
    }

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        log(LOG_INFO, TAG, "onModuleLoaded");
        log(LOG_INFO, TAG, "Process = " + param.getProcessName());
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        String packageName = param.getPackageName();
        ClassLoader loader = param.getClassLoader();

        log(LOG_INFO, TAG, "onPackageReady: " + packageName);

        if (GAME_SPACE.equals(packageName)) {
            log(LOG_INFO, TAG, "GameSpace detected");

            // 기존 자이로 지원 판정 우회
            installGyroscopeHooks(loader);

            // Hyper Response 엔진 관찰 전용
            installTouchHooks(loader);
            installFeatureListHook(loader);
            installGameSpaceUiTraceHooks(loader);

            // APK 내부 Hyper Response 실제 UI 판정 경로 추적
            installHyperResponseApkTraceHooks(loader);
            installPerfTouchKDumpHook(loader);
            installPerfTouchFragmentCallTrace(loader);
            installHyperResponseEyaHooks(loader);
            installWihTraceHooks(loader);
            installPerfTouchModelTraceHook(loader);
            return;
        }

        if (COSA.equals(packageName)) {
            log(LOG_INFO, TAG, "COSA detected");

            // COSA setPerformanceValue(mode, resolution, touch) 호출 관찰
            installCosaPerformanceValueHook(loader);

            // Hyper Response 설정 흐름 관찰 전용
            installPerformanceSettingHooks(loader);
            installCosaNetworkParserHook(loader);
            installDBARouterServiceHook(loader);
            installGameConfigLookupHook(loader);

            // ExtremeTouch / Hyper Response 실제 진입점 관찰
            installExtremeTouchHooks(loader);

            // UI/navigation tracing only. Do not force the device support gate.
        }
    }

    // ================================================================
    // Gyroscope hooks: 기존 동작 유지
    // ================================================================

    private void installGyroscopeHooks(ClassLoader loader) {
        try {
            Class<?> clazz = loader.loadClass(
                    "business.module.gyroscope.GyroscopeConfigFeature"
            );

            log(LOG_INFO, TAG, "GyroscopeConfigFeature FOUND");

            int installed = 0;

            for (Method method : clazz.getDeclaredMethods()) {
                String name = method.getName();
                Class<?>[] params = method.getParameterTypes();

                // r(String): boolean
                if ("r".equals(name)
                        && method.getReturnType() == boolean.class
                        && params.length == 1
                        && params[0] == String.class) {

                    method.setAccessible(true);
                    hook(method).intercept(new GyroGateHooker("r"));

                    log(LOG_INFO, TAG,
                            "Gyroscope hook INSTALLED: " + method);
                    installed++;
                }

                // s(String): boolean
                else if ("s".equals(name)
                        && method.getReturnType() == boolean.class
                        && params.length == 1
                        && params[0] == String.class) {

                    method.setAccessible(true);
                    hook(method).intercept(new GyroGateHooker("s"));

                    log(LOG_INFO, TAG,
                            "Gyroscope hook INSTALLED: " + method);
                    installed++;
                }
            }

            log(LOG_INFO, TAG,
                    "Gyroscope hooks installed = " + installed);

        } catch (Throwable e) {
            log(LOG_ERROR, TAG,
                    "Gyroscope hook ERROR: " + e);
        }
    }

    private class GyroGateHooker implements XposedInterface.Hooker {

        private final String methodName;

        GyroGateHooker(String methodName) {
            this.methodName = methodName;
        }

        @Override
        public Object intercept(
                XposedInterface.Chain chain
        ) throws Throwable {

            Object arg = null;

            if (chain.getExecutable().getParameterCount() > 0) {
                arg = chain.getArg(0);
            }

            String packageName = String.valueOf(arg);

            if (TARGET_GAME.equals(packageName)) {
                log(LOG_INFO, TAG,
                        "GYRO TARGET HIT: " + methodName
                                + "(" + packageName + ") -> true");

                return Boolean.TRUE;
            }

            return chain.proceed();
        }
    }


    // ================================================================
    // ColorOS GameSpace 11.0.7
    // Hyper Response Engine
    //
    // 10.44.36 -> 11.0.7
    // K(eya) + eya.i(List) + vfc/sgc
    //              ↓
    // O(d4b) + d4b.i(List) + knc/pnc
    // ================================================================

    private final Map<Object, Boolean> hyperAdapters = new WeakHashMap<>();

    private void installHyperResponseHooks(ClassLoader loader) {
        try {
            Class<?> fragment = loader.loadClass(
                    "business.module.performance.settings.fragment.PerfTouchSettingFragment");

            // 11.0.7: PerfTouchSettingFragment.O(d4b)
            for (Method m : fragment.getDeclaredMethods()) {
                if (!"O".equals(m.getName())) continue;

                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1 || !"d4b".equals(p[0].getName())) continue;

                m.setAccessible(true);
                hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object adapter = chain.getArg(0);
                        Object result = chain.proceed();

                        if (adapter != null) {
                            synchronized (hyperAdapters) {
                                hyperAdapters.put(adapter, Boolean.TRUE);
                            }
                            log(LOG_INFO, TAG,
                                    "HYPER 11.0.7 ADAPTER = " +
                                            adapter.getClass().getName());
                        }
                        return result;
                    }
                });

                log(LOG_INFO, TAG, "HYPER O(d4b) HOOK = " + m);
            }

            // 11.0.7: d4b.i(List)
            Class<?> adapter = loader.loadClass("d4b");

            for (Method m : adapter.getDeclaredMethods()) {
                if (!"i".equals(m.getName())) continue;

                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1 || !List.class.isAssignableFrom(p[0])) continue;

                m.setAccessible(true);
                hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object self = chain.getThisObject();

                        synchronized (hyperAdapters) {
                            if (!hyperAdapters.containsKey(self)) {
                                return chain.proceed();
                            }
                        }

                        Object arg = chain.getArg(0);
                        if (!(arg instanceof List)) {
                            return chain.proceed();
                        }

                        @SuppressWarnings("unchecked")
                        List<Object> list = (List<Object>) arg;

                        if (containsHyperRow(loader, list)) {
                            log(LOG_INFO, TAG, "HYPER ROW ALREADY EXISTS");
                            return chain.proceed();
                        }

                        if (!insertHyperRow(loader, list)) {
                            log(LOG_INFO, TAG, "HYPER ROW INSERT FAILED");
                            return chain.proceed();
                        }

                        log(LOG_INFO, TAG,
                                "HYPER ROW INSERTED: size=" + list.size());

                        return chain.proceed();
                    }
                });

                log(LOG_INFO, TAG, "HYPER d4b.i(List) HOOK = " + m);
            }

        } catch (Throwable e) {
            log(LOG_ERROR, TAG,
                    "HYPER 11.0.7 HOOK ERROR = " + e);
        }
    }

    private boolean containsHyperRow(ClassLoader loader, List<?> list) {
        try {
            Class<?> row = loader.loadClass("knc");

            for (Object item : list) {
                if (item != null && row.isInstance(item)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean insertHyperRow(ClassLoader loader, List<Object> list) {
        try {
            Class<?> rowClass = loader.loadClass("knc");
            Object row = rowClass.getDeclaredConstructor().newInstance();

            // Prefer inserting next to the sensitivity section.
            int sensitivity = -1;

            for (int i = 0; i < list.size(); i++) {
                Object item = list.get(i);
                String title = findTitle(item);

                if (title.contains("감도")
                        || title.contains("sensitivity")) {
                    sensitivity = i;
                    break;
                }
            }

            if (sensitivity >= 0) {
                list.add(sensitivity, row);
            } else {
                list.add(row);
            }

            return true;

        } catch (Throwable e) {
            log(LOG_ERROR, TAG,
                    "HYPER ROW CREATE ERROR = " + e);
            return false;
        }
    }

    private String findTitle(Object object) {
        if (object == null) return "";

        Class<?> c = object.getClass();

        while (c != null) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    if (f.getType() != String.class
                            && !CharSequence.class.isAssignableFrom(f.getType())) {
                        continue;
                    }

                    f.setAccessible(true);
                    Object value = f.get(object);

                    if (value != null) {
                        String s = value.toString().toLowerCase();

                        if (s.contains("감도")
                                || s.contains("sensitivity")
                                || s.contains("하이퍼")
                                || s.contains("hyper")) {
                            return s;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            c = c.getSuperclass();
        }

        return "";
    }

    // ================================================================
    // Minimal diagnostics
    // ================================================================

    private void installHyperDiagnostics(ClassLoader loader) {
        traceBoolean(loader,
                "business.module.performance.settings.touch.d",
                new String[]{"e", "i"},
                "HYPER GATE");

        traceBoolean(loader,
                "com.coloros.gamespaceui.module.performancemode.PerfModeFeature",
                new String[]{"D0"},
                "TOUCH SUPPORT");

        traceBoolean(loader,
                "business.module.performance.settings.touch.TouchRespondGunGodModeBiz",
                new String[]{"isSupport"},
                "HYPER SUPPORT");
    }

    private void traceBoolean(
            ClassLoader loader,
            String className,
            String[] names,
            String tag
    ) {
        try {
            Class<?> c = loader.loadClass(className);

            for (Method m : c.getDeclaredMethods()) {
                boolean match = false;

                for (String name : names) {
                    if (name.equals(m.getName())) {
                        match = true;
                        break;
                    }
                }

                if (!match || m.getReturnType() != boolean.class) continue;

                m.setAccessible(true);
                hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain)
                            throws Throwable {
                        Object result = chain.proceed();

                        log(LOG_INFO, TAG,
                                tag + " " + m.getName() +
                                        " -> " + result);

                        return result;
                    }
                });
            }

        } catch (Throwable e) {
            log(LOG_ERROR, TAG,
                    tag + " ERROR = " + e);
        }
    }

    // ================================================================
    // Reflection helper
    // ================================================================

    // ================================================================
    // Confirmed TouchRateConfigState force
    //
    // PerformanceSetting$b.l -> TouchRateConfigState
    // TouchRateConfigState.a -> isTouchModeTouchRateEnabled
    //
    // Only the PUBG KR package is forced.
    // ================================================================

    private void forceTouchRateEnabled(Object performanceSetting) {
        if (performanceSetting == null) {
            return;
        }

        try {
            Field stateField = null;
            Class<?> owner = performanceSetting.getClass();

            while (owner != null && stateField == null) {
                try {
                    stateField = owner.getDeclaredField("l");
                } catch (NoSuchFieldException ignored) {
                    owner = owner.getSuperclass();
                }
            }

            if (stateField == null) {
                log(LOG_ERROR, TAG,
                        "TOUCH FORCE: field l NOT FOUND in "
                                + performanceSetting.getClass().getName());
                return;
            }

            stateField.setAccessible(true);
            Object state = stateField.get(performanceSetting);

            if (state == null) {
                log(LOG_ERROR, TAG,
                        "TOUCH FORCE: l state=null");
                return;
            }

            Field enabledField = null;
            owner = state.getClass();

            while (owner != null && enabledField == null) {
                try {
                    enabledField = owner.getDeclaredField("a");
                } catch (NoSuchFieldException ignored) {
                    owner = owner.getSuperclass();
                }
            }

            if (enabledField == null
                    || enabledField.getType() != boolean.class) {
                log(LOG_ERROR, TAG,
                        "TOUCH FORCE: nested boolean field a NOT FOUND in "
                                + state.getClass().getName());
                return;
            }

            enabledField.setAccessible(true);

            boolean before = enabledField.getBoolean(state);

            if (TARGET_GAME.equals(getCurrentTouchForcePackage(performanceSetting))) {
                log(LOG_INFO, TAG,
                        "TOUCH FORCE BEFORE: l.a=" + before
                                + " nestedClass="
                                + state.getClass().getName());

                enabledField.setBoolean(state, true);

                boolean after = enabledField.getBoolean(state);

                log(LOG_INFO, TAG,
                        "TOUCH FORCE AFTER: l.a=" + after);

                log(LOG_INFO, TAG,
                        "TOUCH FORCE APPLIED: "
                                + TARGET_GAME
                                + " -> l.a=true");
            }

        } catch (Throwable e) {
            log(LOG_ERROR, TAG,
                    "TOUCH FORCE ERROR: " + e);
        }
    }

    /*
     * PerformanceSetting$a.a() does not pass the package directly in the
     * returned object. For this test, use the known target because the hook
     * is reached while the target game's configuration is being processed.
     *
     * The d(String) path is already target-filtered before this helper runs.
     */
    private String getCurrentTouchForcePackage(Object performanceSetting) {
        return TARGET_GAME;
    }

    private String describePerformanceSetting(
            Object object
    ) {
        if (object == null) {
            return "null";
        }

        try {
            Class<?> clazz =
                    object.getClass();

            StringBuilder out =
                    new StringBuilder();

            out.append(clazz.getName())
                    .append(" { ");

            Field[] fields =
                    clazz.getDeclaredFields();

            for (Field field : fields) {
                try {
                    field.setAccessible(true);

                    Object value =
                            field.get(object);

                    out.append(field.getName())
                            .append("=")
                            .append(String.valueOf(value))
                            .append(", ");

                } catch (Throwable e) {
                    out.append(field.getName())
                            .append("=<ERROR>, ");
                }
            }

            out.append("}");

            return out.toString();

        } catch (Throwable e) {
            return String.valueOf(object)
                    + " [reflection error: "
                    + e
                    + "]";
        }
    }
}
