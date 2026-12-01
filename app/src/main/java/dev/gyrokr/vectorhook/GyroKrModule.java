package dev.gyrokr.vectorhook;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public class GyroKrModule extends XposedModule {

    private static final String TAG = "OplusGyroKR";

    private static final String GAME_SPACE = "com.oplus.games";
    private static final String TARGET_GAME = "com.pubg.krmobile";

    /*
     * BGMI / PUBG peer package.
     *
     * GameAdfrViewModel.p()에서 이미 지원되는 게임의
     * GameAdfrEntity를 찾아서 PUBG KR에 복제한다.
     */
    private static final String PEER_GAME = "com.pubg.imobile";

    /*
     * Hyper Response / ADFR 관련 클래스
     */
    private static final String ADFR_VIEW_MODEL =
            "com.coloros.gamespaceui.module.adfr.GameAdfrViewModel";

    private static final String ADFR_ENTITY =
            "com.coloros.gamespaceui.module.adfr.db.GameAdfrEntity";

    /*
     * Hyper Response UI Fragment
     */
    private static final String PERF_TOUCH_FRAGMENT =
            "business.module.performance.settings.fragment.PerfTouchSettingFragment";

    /*
     * 로그 레벨
     */
    private static final int LOG_INFO = 4;
    private static final int LOG_ERROR = 6;

    /*
     * 기본 대상 게임
     *
     * 현재는 PUBG KR을 기본 대상으로 한다.
     *
     * 필요하면 여기에 추가 가능:
     *
     * com.tencent.ig
     * com.rekoo.pubgm
     * com.vng.pubgmobile
     */
    private static final Set<String> TARGET_GAMES =
            new HashSet<>();

    static {
        TARGET_GAMES.add(TARGET_GAME);
    }

    public GyroKrModule() {
        super();
    }

    // ================================================================
    // Module loaded
    // ================================================================

    @Override
    public void onModuleLoaded(
            XposedModuleInterface.ModuleLoadedParam param
    ) {
        log(
                LOG_INFO,
                TAG,
                "onModuleLoaded"
        );

        log(
                LOG_INFO,
                TAG,
                "Process = " + param.getProcessName()
        );
    }

    // ================================================================
    // Package ready
    // ================================================================

    @Override
    public void onPackageReady(
            XposedModuleInterface.PackageReadyParam param
    ) {
        String packageName = param.getPackageName();
        ClassLoader loader = param.getClassLoader();

        log(
                LOG_INFO,
                TAG,
                "onPackageReady: " + packageName
        );

        /*
         * ============================================================
         * Oplus GameSpace
         * ============================================================
         */
        if (GAME_SPACE.equals(packageName)) {

            log(
                    LOG_INFO,
                    TAG,
                    "GameSpace detected"
            );

            /*
             * 기존 자이로 지원 판정 우회
             */
            installGyroscopeHooks(loader);

            /*
             * Hyper Response Engine
             *
             * 1. GameAdfrViewModel.p()
             *    -> PUBG KR GameAdfrEntity 주입
             *
             * 2. PerfTouchSettingFragment.n()/r()
             *    -> visibility gate true
             */
            installHyperResponseHooks(loader);

            installHyperResponseVisibilityHooks(loader);

            return;
        }
    }

    // ================================================================
    // Gyroscope
    // ================================================================

    private void installGyroscopeHooks(
            ClassLoader loader
    ) {
        try {

            Class<?> clazz = loader.loadClass(
                    "business.module.gyroscope.GyroscopeConfigFeature"
            );

            log(
                    LOG_INFO,
                    TAG,
                    "GyroscopeConfigFeature FOUND"
            );

            int installed = 0;

            for (Method method : clazz.getDeclaredMethods()) {

                String name = method.getName();

                Class<?>[] params =
                        method.getParameterTypes();

                /*
                 * r(String): boolean
                 */
                if ("r".equals(name)
                        && method.getReturnType() == boolean.class
                        && params.length == 1
                        && params[0] == String.class) {

                    method.setAccessible(true);

                    hook(method).intercept(
                            new GyroGateHooker("r")
                    );

                    log(
                            LOG_INFO,
                            TAG,
                            "Gyroscope hook INSTALLED: " + method
                    );

                    installed++;
                }

                /*
                 * s(String): boolean
                 */
                else if ("s".equals(name)
                        && method.getReturnType() == boolean.class
                        && params.length == 1
                        && params[0] == String.class) {

                    method.setAccessible(true);

                    hook(method).intercept(
                            new GyroGateHooker("s")
                    );

                    log(
                            LOG_INFO,
                            TAG,
                            "Gyroscope hook INSTALLED: " + method
                    );

                    installed++;
                }
            }

            log(
                    LOG_INFO,
                    TAG,
                    "Gyroscope hooks installed = " + installed
            );

        } catch (Throwable e) {

            log(
                    LOG_ERROR,
                    TAG,
                    "Gyroscope hook ERROR: " + e
            );
        }
    }

    // ================================================================
    // Gyroscope hooker
    // ================================================================

    private class GyroGateHooker
            implements XposedInterface.Hooker {

        private final String methodName;

        GyroGateHooker(
                String methodName
        ) {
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

            String packageName =
                    String.valueOf(arg);

            /*
             * PUBG KR
             */
            if (TARGET_GAMES.contains(packageName)) {

                log(
                        LOG_INFO,
                        TAG,
                        "GYRO TARGET HIT: "
                                + methodName
                                + "("
                                + packageName
                                + ") -> true"
                );

                return Boolean.TRUE;
            }

            /*
             * 나머지 게임은 원래 로직 유지
             */
            return chain.proceed();
        }
    }

    // ================================================================
    // Hyper Response
    //
    // GameAdfrViewModel.p()
    //
    // 기존 ADFR 목록에서 BGMI:
    //
    //     com.pubg.imobile
    //
    // 의 GameAdfrEntity를 찾아서
    //
    //     com.pubg.krmobile
    //
    // 로 복제한다.
    // ================================================================

    private void installHyperResponseHooks(
            ClassLoader loader
    ) {
        try {

            Class<?> viewModelClass =
                    loader.loadClass(
                            ADFR_VIEW_MODEL
                    );

            Class<?> entityClass =
                    loader.loadClass(
                            ADFR_ENTITY
                    );

            log(
                    LOG_INFO,
                    TAG,
                    "GameAdfrViewModel FOUND"
            );

            log(
                    LOG_INFO,
                    TAG,
                    "GameAdfrEntity FOUND"
            );

            /*
             * --------------------------------------------------------
             * Entity getter
             * --------------------------------------------------------
             */

            Method getPkgName =
                    findMethod(
                            entityClass,
                            "getPkgName",
                            0
                    );

            Method getState =
                    findMethod(
                            entityClass,
                            "getState",
                            0
                    );

            Method getBrightnessThreshold =
                    findMethod(
                            entityClass,
                            "getBrightnessThreshold",
                            0
                    );

            /*
             * --------------------------------------------------------
             * Entity constructor
             *
             * GameAdfrEntity(String, int, int)
             * --------------------------------------------------------
             */

            Constructor<?> entityConstructor =
                    findEntityConstructor(
                            entityClass
                    );

            if (getPkgName == null) {

                log(
                        LOG_ERROR,
                        TAG,
                        "GameAdfrEntity.getPkgName() NOT FOUND"
                );

                return;
            }

            if (entityConstructor == null) {

                log(
                        LOG_ERROR,
                        TAG,
                        "GameAdfrEntity(String,int,int) NOT FOUND"
                );

                return;
            }

            /*
             * --------------------------------------------------------
             * GameAdfrViewModel.p()
             *
             * no-arg
             * return List
             * --------------------------------------------------------
             */

            Method listMethod = null;

            for (Method method :
                    viewModelClass.getDeclaredMethods()) {

                if (!"p".equals(method.getName())) {
                    continue;
                }

                if (method.getParameterCount() != 0) {
                    continue;
                }

                if (!List.class.isAssignableFrom(
                        method.getReturnType()
                )) {
                    continue;
                }

                listMethod = method;
                break;
            }

            if (listMethod == null) {

                log(
                        LOG_ERROR,
                        TAG,
                        "GameAdfrViewModel.p() NOT FOUND"
                );

                return;
            }

            listMethod.setAccessible(true);

            final Method finalGetPkgName =
                    getPkgName;

            final Method finalGetState =
                    getState;

            final Method finalGetBrightnessThreshold =
                    getBrightnessThreshold;

            final Constructor<?> finalEntityConstructor =
                    entityConstructor;

            hook(listMethod).intercept(
                    new HyperResponseListHooker(
                            finalGetPkgName,
                            finalGetState,
                            finalGetBrightnessThreshold,
                            finalEntityConstructor
                    )
            );

            log(
                    LOG_INFO,
                    TAG,
                    "HYPER RESPONSE LIST HOOK INSTALLED: "
                            + listMethod
            );

        } catch (Throwable e) {

            log(
                    LOG_ERROR,
                    TAG,
                    "Hyper Response hook ERROR: " + e
            );
        }
    }

    // ================================================================
    // Hyper Response list hook
    // ================================================================

    private class HyperResponseListHooker
            implements XposedInterface.Hooker {

        private final Method getPkgName;
        private final Method getState;
        private final Method getBrightnessThreshold;
        private final Constructor<?> entityConstructor;

        HyperResponseListHooker(
                Method getPkgName,
                Method getState,
                Method getBrightnessThreshold,
                Constructor<?> entityConstructor
        ) {
            this.getPkgName =
                    getPkgName;

            this.getState =
                    getState;

            this.getBrightnessThreshold =
                    getBrightnessThreshold;

            this.entityConstructor =
                    entityConstructor;
        }

        @Override
        public Object intercept(
                XposedInterface.Chain chain
        ) throws Throwable {

            Object result =
                    chain.proceed();

            if (!(result instanceof List)) {
                log(
                        LOG_ERROR,
                        TAG,
                        "ADFR p() RESULT IS NOT LIST: "
                                + result
                );

                return result;
            }

            List<?> originalList =
                    (List<?>) result;

            /*
             * 수정 가능한 리스트 확보
             */
            List<Object> list;

            try {

                @SuppressWarnings("unchecked")
                List<Object> temp =
                        (List<Object>) originalList;

                /*
                 * 원본이 immutable일 수 있으므로
                 * 항상 ArrayList로 복사한다.
                 */
                list = new ArrayList<>(temp);

            } catch (Throwable e) {

                log(
                        LOG_ERROR,
                        TAG,
                        "ADFR list copy ERROR: " + e
                );

                return result;
            }

            /*
             * 이미 PUBG KR이 존재하는지 확인
             */
            boolean targetExists = false;

            /*
             * BGMI peer 찾기
             */
            Object peerEntity = null;

            for (Object entity : list) {

                if (entity == null) {
                    continue;
                }

                try {

                    Object pkg =
                            getPkgName.invoke(entity);

                    String packageName =
                            String.valueOf(pkg);

                    /*
                     * 이미 target 존재
                     */
                    if (TARGET_GAME.equals(packageName)) {

                        targetExists = true;
                    }

                    /*
                     * BGMI peer
                     */
                    if (PEER_GAME.equals(packageName)) {

                        peerEntity = entity;
                    }

                } catch (Throwable e) {

                    log(
                            LOG_ERROR,
                            TAG,
                            "ADFR ENTITY READ ERROR: "
                                    + e
                    );
                }
            }

            /*
             * 이미 있으면 그대로 반환
             */
            if (targetExists) {

                log(
                        LOG_INFO,
                        TAG,
                        "ADFR TARGET ALREADY EXISTS: "
                                + TARGET_GAME
                );

                return list;
            }

            /*
             * 기본값
             *
             * peer가 없을 경우:
             *
             * state = 0
             * brightness = -1
             */
            int state = 0;
            int brightnessThreshold = -1;

            /*
             * BGMI 설정을 복제
             */
            if (peerEntity != null) {

                try {

                    if (getState != null) {

                        Object value =
                                getState.invoke(peerEntity);

                        if (value instanceof Number) {

                            state =
                                    ((Number) value).intValue();
                        }
                    }

                } catch (Throwable e) {

                    log(
                            LOG_ERROR,
                            TAG,
                            "ADFR peer state READ ERROR: "
                                    + e
                    );
                }

                try {

                    if (getBrightnessThreshold != null) {

                        Object value =
                                getBrightnessThreshold.invoke(
                                        peerEntity
                                );

                        if (value instanceof Number) {

                            brightnessThreshold =
                                    ((Number) value).intValue();
                        }
                    }

                } catch (Throwable e) {

                    log(
                            LOG_ERROR,
                            TAG,
                            "ADFR peer brightness READ ERROR: "
                                    + e
                    );
                }

                log(
                        LOG_INFO,
                        TAG,
                        "ADFR PEER FOUND: "
                                + PEER_GAME
                                + " state="
                                + state
                                + " brightness="
                                + brightnessThreshold
                );

            } else {

                log(
                        LOG_INFO,
                        TAG,
                        "ADFR PEER NOT FOUND: "
                                + PEER_GAME
                                + " -> using defaults"
                );
            }

            /*
             * PUBG KR Entity 생성
             */
            try {

                Object targetEntity =
                        entityConstructor.newInstance(
                                TARGET_GAME,
                                state,
                                brightnessThreshold
                        );

                list.add(targetEntity);

                log(
                        LOG_INFO,
                        TAG,
                        "ADFR TARGET INJECTED: "
                                + TARGET_GAME
                                + " state="
                                + state
                                + " brightness="
                                + brightnessThreshold
                );

            } catch (Throwable e) {

                log(
                        LOG_ERROR,
                        TAG,
                        "ADFR TARGET INJECT ERROR: "
                                + e
                );
            }

            /*
             * 수정된 ArrayList 반환
             */
            return list;
        }
    }

    // ================================================================
    // Hyper Response visibility gate
    //
    // APK 분석에서 확인된:
    //
    // PerfTouchSettingFragment
    //
    //     n(PerfTouchSettingFragment): boolean
    //     r(PerfTouchSettingFragment): boolean
    //
    // 두 메서드가 checkRefreshRateAndTouchResponseVisibility
    // 경로에 연결되어 있음.
    //
    // n()/r() 모두:
    //
    //     Fragment -> boolean
    //
    // 형태이므로 해당 메서드만 true로 만든다.
    // ================================================================

    private void installHyperResponseVisibilityHooks(
            ClassLoader loader
    ) {
        try {

            Class<?> fragmentClass =
                    loader.loadClass(
                            PERF_TOUCH_FRAGMENT
                    );

            log(
                    LOG_INFO,
                    TAG,
                    "PerfTouchSettingFragment FOUND"
            );

            int installed = 0;

            for (Method method :
                    fragmentClass.getDeclaredMethods()) {

                String name =
                        method.getName();

                /*
                 * n / r만 대상으로 한다.
                 */
                if (!"n".equals(name)
                        && !"r".equals(name)) {
                    continue;
                }

                /*
                 * boolean 반환
                 */
                if (method.getReturnType()
                        != boolean.class) {
                    continue;
                }

                /*
                 * 인자 1개
                 */
                if (method.getParameterCount()
                        != 1) {
                    continue;
                }

                /*
                 * 인자가 자기 Fragment 타입
                 */
                if (method.getParameterTypes()[0]
                        != fragmentClass) {
                    continue;
                }

                method.setAccessible(true);

                hook(method).intercept(
                        new HyperResponseVisibilityHooker(
                                name
                        )
                );

                log(
                        LOG_INFO,
                        TAG,
                        "HYPER RESPONSE VISIBILITY HOOK INSTALLED: "
                                + method
                );

                installed++;
            }

            log(
                    LOG_INFO,
                    TAG,
                    "HYPER RESPONSE VISIBILITY HOOKS INSTALLED = "
                            + installed
            );

        } catch (Throwable e) {

            log(
                    LOG_ERROR,
                    TAG,
                    "Hyper Response visibility hook ERROR: "
                            + e
            );
        }
    }

    // ================================================================
    // Visibility hooker
    // ================================================================

    private class HyperResponseVisibilityHooker
            implements XposedInterface.Hooker {

        private final String methodName;

        HyperResponseVisibilityHooker(
                String methodName
        ) {
            this.methodName =
                    methodName;
        }

        @Override
        public Object intercept(
                XposedInterface.Chain chain
        ) throws Throwable {

            /*
             * 원래 값은 기록하지 않고
             * 해당 gate만 true로 강제한다.
             */
            log(
                    LOG_INFO,
                    TAG,
                    "HYPER RESPONSE VISIBILITY HIT: "
                            + methodName
                            + " -> true"
            );

            return Boolean.TRUE;
        }
    }

    // ================================================================
    // Reflection helpers
    // ================================================================

    private Method findMethod(
            Class<?> clazz,
            String name,
            int parameterCount
    ) {

        try {

            for (Method method :
                    clazz.getDeclaredMethods()) {

                if (!name.equals(method.getName())) {
                    continue;
                }

                if (method.getParameterCount()
                        != parameterCount) {
                    continue;
                }

                method.setAccessible(true);

                return method;
            }

        } catch (Throwable e) {

            log(
                    LOG_ERROR,
                    TAG,
                    "findMethod ERROR: "
                            + clazz.getName()
                            + "."
                            + name
                            + ": "
                            + e
            );
        }

        return null;
    }

    // ================================================================
    // GameAdfrEntity constructor finder
    // ================================================================

    private Constructor<?> findEntityConstructor(
            Class<?> entityClass
    ) {

        try {

            for (Constructor<?> constructor :
                    entityClass.getDeclaredConstructors()) {

                Class<?>[] params =
                        constructor.getParameterTypes();

                if (params.length != 3) {
                    continue;
                }

                if (params[0] != String.class) {
                    continue;
                }

                /*
                 * int / Integer 모두 허용
                 */
                if (!isIntType(params[1])) {
                    continue;
                }

                if (!isIntType(params[2])) {
                    continue;
                }

                constructor.setAccessible(true);

                log(
                        LOG_INFO,
                        TAG,
                        "ADFR ENTITY CONSTRUCTOR FOUND: "
                                + constructor
                );

                return constructor;
            }

        } catch (Throwable e) {

            log(
                    LOG_ERROR,
                    TAG,
                    "findEntityConstructor ERROR: "
                            + e
            );
        }

        return null;
    }

    private boolean isIntType(
            Class<?> clazz
    ) {

        return clazz == int.class
                || clazz == Integer.class;
    }
}
