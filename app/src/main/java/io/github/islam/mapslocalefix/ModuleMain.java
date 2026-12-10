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
 * Bug: in updateFromImpl, after copying the modified record into the pending-
 * write record, the code short-circuits — once night mode changed, the locale
 * and gender copies are skipped. Google Maps and YouTube set a per-app night
 * mode, so their locale never reaches disk and is reset on every reboot.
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
        log(Log.INFO, TAG, "onModuleLoaded in " + param.getProcessName()
                + " framework=" + getFrameworkName()
                + " version=" + getFrameworkVersion()
                + " api=" + getApiVersion());
    }

    @Override
    public void onSystemServerStarting(@NonNull SystemServerStartingParam param) {
        log(Log.INFO, TAG, "onSystemServerStarting");
        installHook(param.getClassLoader());
    }

    private void installHook(ClassLoader cl) {
        if (hooked) {
            log(Log.INFO, TAG, "already hooked, skipping");
            return;
        }
        if (cl == null) {
            log(Log.WARN, TAG, "classloader is null, aborting");
            return;
        }

        try {
            log(Log.INFO, TAG, "classloader=" + cl);
            Class<?> pcp = Class.forName(PCP_CLASS, false, cl);
            log(Log.INFO, TAG, "loaded " + pcp);

            Class<?> recordCls = Class.forName(RECORD_CLASS, false, cl);
            log(Log.INFO, TAG, "loaded " + recordCls);

            Method target = findUpdateFromImpl(pcp);
            if (target == null) {
                log(Log.ERROR, TAG, "updateFromImpl(String,int,*) NOT found — methods:");
                for (Method m : pcp.getDeclaredMethods()) {
                    log(Log.WARN, TAG, "  " + m.toString());
                }
                return;
            }
            log(Log.INFO, TAG, "target: " + target);

            final Field fLock         = accessible(pcp, "mLock");
            final Field fModified     = accessible(pcp, "mModified");
            final Field fPendingWrite = accessible(pcp, "mPendingWrite");
            final Field fRecLocales   = accessible(recordCls, "mLocales");
            final Field fRecGender    = accessibleOrNull(recordCls, "mGrammaticalGender");
            log(Log.INFO, TAG, "resolved fields; gender field present=" + (fRecGender != null));

            hook(target).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    String p   = (String) chain.getArg(0);
                    int    uid = (Integer) chain.getArg(1);

                    Object lock = fLock.get(self);
                    if (lock == null) {
                        log(Log.WARN, TAG, "lock is null for " + p);
                        return result;
                    }
                    synchronized (lock) {
                        SparseArray<?> mod  = (SparseArray<?>) fModified.get(self);
                        SparseArray<?> pend = (SparseArray<?>) fPendingWrite.get(self);
                        Object modRec  = findRecord(mod,  uid, p);
                        Object pendRec = findRecord(pend, uid, p);

                        if (modRec == null || pendRec == null) {
                            log(Log.INFO, TAG, "no pending write for " + p
                                    + " (mod=" + (modRec != null) + " pend=" + (pendRec != null) + ")");
                            return result;
                        }

                        Object srcLocales = fRecLocales.get(modRec);
                        Object dstLocales = fRecLocales.get(pendRec);
                        if (srcLocales != null && !srcLocales.equals(dstLocales)) {
                            fRecLocales.set(pendRec, srcLocales);
                            log(Log.INFO, TAG, "patched locales for " + p + " -> " + srcLocales);
                        }
                        if (fRecGender != null) {
                            Object srcGender = fRecGender.get(modRec);
                            Object dstGender = fRecGender.get(pendRec);
                            if (srcGender != null && !srcGender.equals(dstGender)) {
                                fRecGender.set(pendRec, srcGender);
                                log(Log.INFO, TAG, "patched gender for " + p + " -> " + srcGender);
                            }
                        }
                    }
                } catch (Throwable t) {
                    log(Log.WARN, TAG, "fix failed", t);
                }
                return result;
            });

            hooked = true;
            log(Log.INFO, TAG, "HOOK INSTALLED on " + target);
        } catch (ClassNotFoundException e) {
            log(Log.ERROR, TAG, "class not found: " + e.getMessage(), e);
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

    private static Object findRecord(SparseArray<?> outer, int userId, String pkg) {
        if (outer == null) return null;
        Object userMap = outer.get(userId);
        if (userMap instanceof Map) {
            return ((Map<?, ?>) userMap).get(pkg);
        }
        return null;
    }
}
