package com.github.awruff.quickdraw;

import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

final class CachingTransformer implements InvocationHandler {
    // Mixin can only generate Target$Name$<32 hex digits> classes after transforming Target, so Target can't be cached.
    private static final Pattern UNCACHEABLE = Pattern.compile(
            "org/spongepowered/asm/synthetic/|mixinextras/sugar/|\\$[0-9a-f]{32}(?![0-9a-f])");

    private static final String OWN_PACKAGE = CachingTransformer.class.getPackage().getName() + ".";

    private final IMixinTransformer delegate;
    private final TransformCache cache;

    CachingTransformer(IMixinTransformer delegate, TransformCache cache) {
        this.delegate = delegate;
        this.cache = cache;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getName().equals("transformClassBytes")) {
            return transformClassBytes((String) args[0], (String) args[1], (byte[]) args[2]);
        }
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private byte[] transformClassBytes(String name, String transformedName, byte[] input) {
        if (input == null || name.startsWith(OWN_PACKAGE)) return delegate.transformClassBytes(name, transformedName, input);

        long crc = TransformCache.crc(input);
        byte[] cached = cache.lookup(name, input, crc);
        if (cached != null) return cached;

        byte[] output = delegate.transformClassBytes(name, transformedName, input);
        if (output != null && !UNCACHEABLE.matcher(new String(output, StandardCharsets.ISO_8859_1)).find()) {
            cache.store(name, input, crc, output);
        }
        return output;
    }
}
