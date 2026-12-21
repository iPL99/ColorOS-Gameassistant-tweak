package dev.gyrokr.vectorhook;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public class GyroKrModule extends XposedModule {

    private static final String TAG = "OplusGyroKR";
    private static final String GAME_SPACE = "com.oplus.games";

    // 기본 대상 게임 패키지 목록 (파일 없이도 항상 포함됨)
    private static final Set<String> DEFAULT_TARGET_GAMES = new LinkedHashSet<>(Arrays.asList(
            "com.pubg.krmobile",   // 배틀그라운드 모바일 (한국)
            "com.tencent.ig",      // PUBG MOBILE (글로벌)
            "com.rekoo.pubgm",     // PUBG MOBILE (대만)
            "com.vng.pubgmobile"   // PUBG MOBILE (베트남)
    ));

    private static final String[] CONFIG_PATHS = {
            "/sdcard/Android/data/com.oplus.games/files/gyrokr_packages.txt",
            "/data/data/com.oplus.games/files/gyrokr_packages.txt"
    };
    private static final long RELOAD_INTERVAL_MS = 3000;

    private volatile Set<String> cachedTargets = DEFAULT_TARGET_GAMES;
    private volatile long lastCheckMs = 0;
    private volatile String lastSignature = "";

    /** 기본 목록 + 설정 파일 목록. 파일이 바뀌면 자동으로 다시 읽는다. */
    private Set<String> getTargetGames() {
        long now = System.currentTimeMillis();
        if (now - lastCheckMs < RELOAD_INTERVAL_MS) {
            return cachedTargets;
        }
        lastCheckMs = now;

        try {
            StringBuilder signature = new StringBuilder();
            for (String path : CONFIG_PATHS) {
                File f = new File(path);
                signature.append(path).append(':')
                        .append(f.isFile() ? f.lastModified() + "/" + f.length() : "-")
                        .append(';');
            }
            if (signature.toString().equals(lastSignature)) {
                return cachedTargets;
            }

            Set<String> merged = new LinkedHashSet<>(DEFAULT_TARGET_GAMES);
            for (String path : CONFIG_PATHS) {
                File f = new File(path);
                if (!f.isFile() || !f.canRead()) {
                    continue;
                }
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        int hash = line.indexOf('#');
                        if (hash >= 0) {
                            line = line.substring(0, hash);
                        }
                        line = line.trim();
                        if (!line.isEmpty()) {
                            merged.add(line);
                        }
                    }
                } catch (Throwable e) {
                    log(LOG_ERROR, TAG, "config read ERROR (" + path + "): " + e);
                }
            }

            lastSignature = signature.toString();
            cachedTargets = merged;
            log(LOG_INFO, TAG, "target games = " + merged);
        } catch (Throwable e) {
            log(LOG_ERROR, TAG, "config load ERROR: " + e);
        }
        return cachedTargets;
    }

    // Hyper Response Engine (ADFR) support list
    private static final String PEER_GAME = "com.pubg.imobile"; // BGMI: 엔티티 값 복제용
    private static final String ADFR_VIEW_MODEL =
            "com.coloros.gamespaceui.module.adfr.GameAdfrViewModel";
    private static final String ADFR_ENTITY =
            "com.coloros.gamespaceui.module.adfr.db.GameAdfrEntity";
    // 업데이트로 패키지/클래스명이 바뀐 경우를 대비한 후보들
    private static final String[] ADFR_VIEW_MODEL_CANDIDATES = {
            ADFR_VIEW_MODEL,
            "com.coloros.gamespaceui.module.adfr.a",   // 11.2.4: 지원 목록/조회 로직이 여기로 이동
            "business.module.adfr.GameAdfrViewModel",
            "com.oplus.games.module.adfr.GameAdfrViewModel"
    };
    private static final String[] ADFR_ENTITY_CANDIDATES = {
            ADFR_ENTITY,
            "business.module.adfr.db.GameAdfrEntity",
            "com.oplus.games.module.adfr.db.GameAdfrEntity",
            "com.coloros.gamespaceui.module.adfr.GameAdfrEntity"
    };
    private static final String[] ADFR_FEATURE_CANDIDATES = {
            "com.coloros.gamespaceui.module.adfr.GameAdfrFeature",
            "business.module.adfr.GameAdfrFeature"
    };

    private static final int LOG_INFO = 4;
    private static final int LOG_ERROR = 6;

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

        if (!GAME_SPACE.equals(packageName)) {
            return;
        }

        log(LOG_INFO, TAG, "GameSpace detected");
        installGyroscopeHooks(loader);
        installHyperResponseHooks(loader);
    }

    // ================================================================
    // Gyroscope support hooks (변경 없음)
    // ================================================================

    private void installGyroscopeHooks(ClassLoader loader) {
        try {
            Class<?> clazz = loadFirst(loader, new String[]{
                    "business.module.gyroscope.GyroscopeConfigFeature", // 구버전
                    "business.module.gyroscope.a"                       // 11.2.4 (R8 난독화)
            });
            if (clazz == null) {
                log(LOG_ERROR, TAG, "Gyroscope class NOT found");
                return;
            }

            log(LOG_INFO, TAG, "GyroscopeConfigFeature FOUND");

            int installed = 0;

            for (Method method : clazz.getDeclaredMethods()) {
                String name = method.getName();
                Class<?>[] params = method.getParameterTypes();

                if (isGyroGateName(name)
                        && method.getReturnType() == boolean.class
                        && params.length == 1
                        && params[0] == String.class) {

                    method.setAccessible(true);
                    hook(method).intercept(new GyroGateHooker(name));

                    log(LOG_INFO, TAG, "Gyroscope hook INSTALLED: " + method);
                    installed++;
                }
            }

            log(LOG_INFO, TAG, "Gyroscope hooks installed = " + installed);

        } catch (Throwable e) {
            log(LOG_ERROR, TAG, "Gyroscope hook ERROR: " + e);
        }
    }

    /** 구버전 r/s, 11.2.4 g/h, 그리고 난독화 안 되는 isFeatureEnabled */
    private static boolean isGyroGateName(String n) {
        return "g".equals(n) || "h".equals(n) || "r".equals(n) || "s".equals(n)
                || "isFeatureEnabled".equals(n);
    }

    private class GyroGateHooker implements XposedInterface.Hooker {

        private final String methodName;

        GyroGateHooker(String methodName) {
            this.methodName = methodName;
        }

        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object arg = null;

            if (chain.getExecutable().getParameterCount() > 0) {
                arg = chain.getArg(0);
            }

            String packageName = String.valueOf(arg);

            if (getTargetGames().contains(packageName)) {
                log(LOG_INFO, TAG, "GYRO TARGET HIT: " + methodName
                        + "(" + packageName + ") -> true");
                return Boolean.TRUE;
            }

            return chain.proceed();
        }
    }

    // ================================================================
    // Hyper Response Engine (ADFR support list)
    //
    // 난독화된 메서드 이름(p, i 등)에 의존하지 않고 "시그니처/타입"으로 찾는다.
    //   (A) 인자 없음 + List<GameAdfrEntity> 반환  -> 지원 게임 목록: 대상 게임 추가
    //   (B) String 1개 + GameAdfrEntity 반환       -> 패키지로 조회: null이면 대상 게임 엔티티 반환
    // 어느 쪽이 살아있든 하나만 걸려도 섹션이 만들어진다.
    // 설치 시 클래스/메서드 구조를 로그로 덤프하므로, 그래도 안 되면 그 로그를 확인.
    // ================================================================

    private Class<?> loadFirst(ClassLoader loader, String[] names) {
        for (String n : names) {
            try {
                return loader.loadClass(n);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private void dumpClass(String label, Class<?> c) {
        try {
            log(LOG_INFO, TAG, "[dump] " + label + " = " + c.getName()
                    + " super=" + c.getSuperclass());
            for (Field f : c.getDeclaredFields()) {
                log(LOG_INFO, TAG, "[dump]   field " + f.getType().getSimpleName()
                        + " " + f.getName());
            }
            for (Constructor<?> k : c.getDeclaredConstructors()) {
                log(LOG_INFO, TAG, "[dump]   ctor " + k);
            }
            for (Method m : c.getDeclaredMethods()) {
                log(LOG_INFO, TAG, "[dump]   method " + m.toGenericString());
            }
        } catch (Throwable e) {
            log(LOG_ERROR, TAG, "dump ERROR (" + label + "): " + e);
        }
    }

    /** GameAdfrEntity 접근자 모음 (이름이 바뀌어도 타입으로 복구) */
    private class EntityAccess {
        final Class<?> entity;
        Method pkgGetter;
        Method stateGetter;
        Method brightnessGetter;
        Constructor<?> ctor;

        EntityAccess(Class<?> entity) throws Throwable {
            this.entity = entity;

            pkgGetter = findGetter("getPkgName", String.class, 0);
            stateGetter = findGetter("getState", int.class, 0);
            brightnessGetter = findGetter("getBrightnessThreshold", int.class, 1);

            // 생성자: (String,int,int) 우선, 없으면 첫 인자가 String인 생성자
            try {
                ctor = entity.getDeclaredConstructor(String.class, int.class, int.class);
            } catch (Throwable e) {
                for (Constructor<?> k : entity.getDeclaredConstructors()) {
                    Class<?>[] p = k.getParameterTypes();
                    if (p.length == 0 || p[0] != String.class) {
                        continue;
                    }
                    if (p[p.length - 1].getName().contains("DefaultConstructorMarker")) {
                        continue; // 코틀린 synthetic 생성자 제외
                    }
                    ctor = k;
                    break;
                }
            }
            if (ctor == null) {
                throw new IllegalStateException("entity ctor not found");
            }
            ctor.setAccessible(true);
        }

        private Method findGetter(String preferred, Class<?> type, int nth) {
            try {
                Method m = entity.getDeclaredMethod(preferred);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
            int idx = 0;
            for (Method m : entity.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == type
                        && !Modifier.isStatic(m.getModifiers())) {
                    if (idx == nth) {
                        m.setAccessible(true);
                        return m;
                    }
                    idx++;
                }
            }
            return null;
        }

        String pkgOf(Object item) {
            try {
                return pkgGetter == null ? null : (String) pkgGetter.invoke(item);
            } catch (Throwable e) {
                return null;
            }
        }

        int intOf(Method getter, Object item, int def) {
            try {
                return getter == null ? def : (Integer) getter.invoke(item);
            } catch (Throwable e) {
                return def;
            }
        }

        Object make(String pkg, int state, int brightness) throws Throwable {
            Class<?>[] types = ctor.getParameterTypes();
            Object[] args = new Object[types.length];
            int intIdx = 0;
            for (int i = 0; i < types.length; i++) {
                Class<?> t = types[i];
                if (i == 0 && t == String.class) {
                    args[i] = pkg;
                } else if (t == int.class) {
                    args[i] = (intIdx++ == 0) ? state : brightness;
                } else if (t == boolean.class) {
                    args[i] = false;
                } else if (t == long.class) {
                    args[i] = 0L;
                } else if (t == float.class) {
                    args[i] = 0f;
                } else if (t == double.class) {
                    args[i] = 0d;
                } else {
                    args[i] = null;
                }
            }
            return ctor.newInstance(args);
        }
    }

    private boolean listOfEntity(Method m, Class<?> entity) {
        try {
            Type g = m.getGenericReturnType();
            if (g instanceof ParameterizedType) {
                for (Type a : ((ParameterizedType) g).getActualTypeArguments()) {
                    if (a == entity || String.valueOf(a).contains(entity.getName())) {
                        return true;
                    }
                    // List<? extends GameAdfrEntity>
                    if (String.valueOf(a).contains(entity.getSimpleName())) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void installHyperResponseHooks(ClassLoader loader) {
        for (String name : ADFR_VIEW_MODEL_CANDIDATES) {
            try {
                Class<?> c = loader.loadClass(name);
                log(LOG_INFO, TAG, "ADFR candidate loaded: " + name);
                installHyperResponseHooksFor(loader, c);
            } catch (Throwable ignored) {
            }
        }
    }

    private void installHyperResponseHooksFor(ClassLoader loader, Class<?> viewModel) {
        try {
            Class<?> entity = loadFirst(loader, ADFR_ENTITY_CANDIDATES);
            Class<?> feature = loadFirst(loader, ADFR_FEATURE_CANDIDATES);

            if (viewModel == null || entity == null) {
                log(LOG_ERROR, TAG, "ADFR classes NOT found (viewModel="
                        + viewModel + ", entity=" + entity
                        + ") -> 앱 업데이트로 클래스명이 바뀐 것. jadx로 'adfr' 검색 필요");
                return;
            }

            log(LOG_INFO, TAG, "GameAdfrViewModel / GameAdfrEntity FOUND");
            dumpClass("viewModel", viewModel);
            dumpClass("entity", entity);
            if (feature != null) {
                dumpClass("feature", feature);
            }

            EntityAccess access = new EntityAccess(entity);

            int listHooks = 0;
            int lookupHooks = 0;

            for (Method method : viewModel.getDeclaredMethods()) {
                if (Modifier.isAbstract(method.getModifiers()) || method.isSynthetic()) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                Class<?> ret = method.getReturnType();

                // (C) 클라우드 기능 게이트: (String) -> boolean  (11.2.4의 k/l)
                if (params.length == 1 && params[0] == String.class && ret == boolean.class) {
                    method.setAccessible(true);
                    hook(method).intercept(new GyroGateHooker(method.getName()));
                    log(LOG_INFO, TAG, "ADFR gate hook INSTALLED: " + method);
                    continue;
                }

                // (A) 지원 목록: () -> List<GameAdfrEntity>
                if (params.length == 0 && List.class.isAssignableFrom(ret)
                        && listOfEntity(method, entity)) {
                    method.setAccessible(true);
                    hook(method).intercept(new AdfrListHooker(access));
                    log(LOG_INFO, TAG, "ADFR list hook INSTALLED: " + method);
                    listHooks++;
                    continue;
                }

                // (B) 조회: (String) -> GameAdfrEntity
                if (params.length == 1 && params[0] == String.class && ret == entity) {
                    method.setAccessible(true);
                    hook(method).intercept(new AdfrLookupHooker(access));
                    log(LOG_INFO, TAG, "ADFR lookup hook INSTALLED: " + method);
                    lookupHooks++;
                }
            }

            // 제네릭 정보가 지워진 경우: 인자 없는 List 반환 메서드를 내용 검사 방식으로 후킹
            if (listHooks == 0) {
                for (Method method : viewModel.getDeclaredMethods()) {
                    if (method.getParameterCount() == 0
                            && List.class.isAssignableFrom(method.getReturnType())
                            && !method.isSynthetic()) {
                        method.setAccessible(true);
                        hook(method).intercept(new AdfrListHooker(access));
                        log(LOG_INFO, TAG, "ADFR list hook (fallback) INSTALLED: " + method);
                        listHooks++;
                    }
                }
            }

            log(LOG_INFO, TAG, "ADFR hooks: list=" + listHooks + ", lookup=" + lookupHooks);
            if (listHooks == 0 && lookupHooks == 0) {
                log(LOG_ERROR, TAG, "ADFR hook NOT installed: 위 [dump] 로그로 새 구조 확인 필요"
                        + " (Flow/StateFlow 반환이거나 다른 클래스로 이동했을 가능성)");
            }

        } catch (Throwable e) {
            log(LOG_ERROR, TAG, "Hyper response hook ERROR: " + e);
        }
    }

    /** (A) 지원 게임 목록에 대상 게임 엔티티 추가 */
    private class AdfrListHooker implements XposedInterface.Hooker {

        private final EntityAccess access;
        private boolean logged = false;

        AdfrListHooker(EntityAccess access) {
            this.access = access;
        }

        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object result = chain.proceed();

            try {
                if (!(result instanceof List)) {
                    return result;
                }

                List<?> source = (List<?>) result;
                Object peer = null;
                Set<String> existing = new HashSet<>();

                for (Object item : source) {
                    if (item == null) {
                        continue;
                    }
                    // 다른 종류의 List(엔티티 아님)면 건드리지 않는다
                    if (!access.entity.isInstance(item)) {
                        return result;
                    }
                    String pkg = access.pkgOf(item);
                    existing.add(pkg);
                    if (PEER_GAME.equals(pkg)) {
                        peer = item;
                    }
                }

                List<String> missing = new ArrayList<>();
                for (String target : getTargetGames()) {
                    if (!existing.contains(target)) {
                        missing.add(target);
                    }
                }
                if (missing.isEmpty()) {
                    return result;
                }

                int state = 0;
                int brightness = -1;
                if (peer != null) {
                    state = access.intOf(access.stateGetter, peer, 0);
                    brightness = access.intOf(access.brightnessGetter, peer, -1);
                }

                List<Object> merged = new ArrayList<>(source.size() + missing.size());
                merged.addAll(source);
                for (String target : missing) {
                    merged.add(access.make(target, state, brightness));
                }

                if (!logged) {
                    logged = true;
                    log(LOG_INFO, TAG, "ADFR list: injected " + missing
                            + " (peer=" + (peer != null)
                            + ", state=" + state
                            + ", brightness=" + brightness
                            + ", size=" + merged.size() + ")");
                }

                return merged;

            } catch (Throwable e) {
                log(LOG_ERROR, TAG, "ADFR list inject ERROR: " + e);
                return result;
            }
        }
    }

    /** (B) 패키지명으로 엔티티를 조회하는 메서드: 결과가 null이면 대상 게임용 엔티티 반환 */
    private class AdfrLookupHooker implements XposedInterface.Hooker {

        private final EntityAccess access;
        private final Set<String> logged = new HashSet<>();

        AdfrLookupHooker(EntityAccess access) {
            this.access = access;
        }

        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object result = chain.proceed();
            if (result != null) {
                return result;
            }

            try {
                Object arg = chain.getArg(0);
                String pkg = arg == null ? null : String.valueOf(arg);
                if (pkg == null || !getTargetGames().contains(pkg)) {
                    return null;
                }

                // BGMI 엔티티 값을 복제하려고 한 번 더 조회 (재귀 후킹 방지를 위해 실패해도 무시)
                int state = 0;
                int brightness = -1;
                try {
                    Object peer = chain.getExecutable() instanceof Method
                            ? invokeOriginal(chain, PEER_GAME) : null;
                    if (peer != null) {
                        state = access.intOf(access.stateGetter, peer, 0);
                        brightness = access.intOf(access.brightnessGetter, peer, -1);
                    }
                } catch (Throwable ignored) {
                }

                Object created = access.make(pkg, state, brightness);
                if (logged.add(pkg)) {
                    log(LOG_INFO, TAG, "ADFR lookup: injected " + pkg
                            + " (state=" + state + ", brightness=" + brightness + ")");
                }
                return created;

            } catch (Throwable e) {
                log(LOG_ERROR, TAG, "ADFR lookup inject ERROR: " + e);
                return null;
            }
        }

        private Object invokeOriginal(XposedInterface.Chain chain, String pkg) {
            // 인스턴스 메서드라 this 가 필요 -> 안전하게 포기하고 기본값 사용
            return null;
        }
    }
}
