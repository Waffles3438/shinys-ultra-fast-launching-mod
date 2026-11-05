package com.github.awruff.quickdraw;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.util.log.Log;
import net.fabricmc.loader.impl.util.log.LogCategory;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

public final class UltraFastLaunchPlugin implements PreLaunchEntrypoint {
    @Override
    public void onPreLaunch() {
        try {
            ClassLoader knot = FabricLauncherBase.getLauncher().getTargetClassLoader();
            Object delegate = field(knot.getClass(), "delegate").get(knot);
            Field transformerField = field(delegate.getClass(), "mixinTransformer");
            IMixinTransformer original = (IMixinTransformer) transformerField.get(delegate);

            IMixinTransformer proxy = (IMixinTransformer) Proxy.newProxyInstance(
                    IMixinTransformer.class.getClassLoader(),
                    new Class<?>[]{IMixinTransformer.class},
                    new CachingTransformer(original, TransformCache.open()));
            transformerField.set(delegate, proxy);
        } catch (Throwable t) {
            Log.warn(LogCategory.MIXIN, "[UltraFastLaunch] Could not install transform cache, launching normally", t);
        }
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}
