package io.github.islam.mapslocalefix;

import android.util.Log;
import android.util.SparseArray;

import androidx.annotation.NonNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import io.github.libxposed.api.XposedModule;

/**
 * Fixes AOSP PackageConfigPersister.updateFromImpl so that per-app locale (and
 * grammatical gender) are persisted even when a per-app night mode is also set.
 *
 * Bug: in updateFromImpl, after copying the modified record into the pending-write
 * record, the code short-circuits — once night-mode changed, the locale and
 * gender copies are skipped. Google Maps and YouTube set a per-app night mode,
 * so their locale never reaches disk and is reset on every reboot.
 *
 * Fix: after the original method runs, inside mLock, mirror mLocales and
 * mGrammaticalGender from the modified record to the pending-write record.
 * The persister thread writes from that same record, so our copy makes it to
 * /data/system_ce/0/package_configs/<pkg>_config.xml.
 */
public class ModuleMain extends XposedModule {

    private static final String TAG = "MapsLocaleFix";
    private static final String PCP_CLASS =
            "com.android.server.wm.PackageConfigPersister";
    private static final String RECORD_CLASS =
            "com.android.server.wm.PackageConfigPersister$PackageConfigRecord";

    private boolean hooked;

    @Override
    public void onModuleLoaded(@NonNull ModuleLoadedParam param) {
        log(Log.INFO, TAG, "onModuleLoaded: " + param.getProcessName());
    }

    @Override
    public void onPackageLoaded(@NonNull PackageLoadedParam param) {
        if (hooked) return;
        if (!"android".equals(param.getPackageName())) return;
        if (!param.isFirstPackage()) return;

        ClassLoader cl = param.getDefaultClassLoader();
        if (cl == null) return;

        try {
            Class<?> pcp = Class.forName(PCP_CLASS, false, cl);
            Class<?> recordCls = Class.forName(RECORD_CLASS, false, cl);

            Method target = findUpdateFromImpl(pcp);
            if (target == null) {
                log(Log.WARN, TAG, "updateFromImpl(String, int, *) not found");
                return;
            }

            final Field fLock          = accessible(pcp, "mLock");
            final Field fModified      = accessible(pcp, "mModified");
            final Field fPendingWrite  = accessible(pcp, "mPendingWrite");
            final Field fRecName       = accessible(recordCls, "mName");
            final Field fRecUserId     = accessible(recordCls, "mUserId");
            final Field fRecLocales    = accessible(recordCls, "mLocales");
            final Field fRecGender     = accessibleOrNull(recordCls, "mGrammaticalGender");

            hook(target).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    String pkg  = (String) chain.getArg(0);
                    int    uid  = (Integer) chain.getArg(1);
                    if (self == null || pkg == null) return result;

                    Object lock = fLock.get(self);
                    if (lock == null) return result;

                    synchronized (lock) {
                        SparseArray<?> modified = (SparseArray<?>) fModified.get(self);
                        SparseArray<?> pending  = (SparseArray<?>) fPendingWrite.get(self);

                        Object modRec  = findRecord(modified, uid, pkg);
                        Object pendRec = findRecord(pending,  uid, pkg);

                        // If there is nothing pending for this package, updateFromImpl
                        // decided no write was needed — leave it alone.
                        if (modRec == null || pendRec == null) return result;

                        Object srcLocales = fRecLocales.get(modRec);
                        Object dstLocales = fRecLocales.get(pendRec);
                        if (srcLocales != null && !srcLocales.equals(dstLocales)) {
                            fRecLocales.set(pendRec, srcLocales);
                        }

                        if (fRecGender != null) {
                            Object srcGender = fRecGender.get(modRec);
                            Object dstGender = fRecGender.get(pendRec);
                            if (srcGender != null && !srcGender.equals(dstGender)) {
                                fRecGender.set(pendRec, srcGender);
                            }
                        }
                    }
                } catch (Throwable t) {
                    log(Log.WARN, TAG, "fix failed", t);
                }
                return result;
            });

            hooked = true;
            log(Log.INFO, TAG, "hooked " + target);
        } catch (ClassNotFoundException e) {
            log(Log.INFO, TAG, "PackageConfigPersister missing — nothing to do");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "install failed", t);
        }
    }

    private static Method findUpdateFromImpl(Class<?> cls) {
        for (Method m : cls.getDeclaredMethods()) {
            if (!"updateFromImpl".equals(m.getName())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 3 && pt[0] == String.class && pt[1] == int.class) {
                return m;
            }
        }
        return null;
    }

    private static Field accessible(Class<?> cls, String name) throws NoSuchFieldException {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Field accessibleOrNull(Class<?> cls, String name) {
        try { return accessible(cls, name); } catch (NoSuchFieldException e) { return null; }
    }

    /** mModified / mPendingWrite are SparseArray&lt;Map&lt;String, PackageConfigRecord&gt;&gt;. */
    private static Object findRecord(SparseArray<?> outer, int userId, String pkg) {
        if (outer == null) return null;
        Object userMap = outer.get(userId);
        if (userMap instanceof Map) {
            return ((Map<?, ?>) userMap).get(pkg);
        }
        return null;
    }
}
