package jp.vemi.ste.domain.engine;

import java.io.IOException;
import freemarker.cache.StringTemplateLoader;
import freemarker.core.TemplateClassResolver;
import freemarker.template.*;
import jp.vemi.ste.domain.DictionaryMetaData;
import jp.vemi.ste.domain.context.SteContext.StringContent;

/** Stencil templates may render data and explicitly exposed legacy conversion helpers only. */
public final class StencilTemplateSecurity {
    private StencilTemplateSecurity() {}

    public static Configuration configuration(StringTemplateLoader loader) {
        var cfg = new Configuration(Configuration.VERSION_2_3_29);
        cfg.setTemplateLoader(loader);
        cfg.setDefaultEncoding("UTF-8");
        cfg.setLocalizedLookup(false);
        cfg.setLogTemplateExceptions(false);
        cfg.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
        cfg.setFallbackOnNullLoopVariable(false);
        cfg.setNewBuiltinClassResolver(TemplateClassResolver.ALLOWS_NOTHING_RESOLVER);
        cfg.setAPIBuiltinEnabled(false);
        cfg.setObjectWrapper(new RestrictedWrapper());
        return cfg;
    }

    /** Parse-only syntax check; no Java class resolution or external template loader. */
    public static void validate(String text) throws IOException {
        var loader = new StringTemplateLoader();
        loader.putTemplate("stencil.ftl", text);
        configuration(loader).getTemplate("stencil.ftl");
    }

    private static class RestrictedWrapper extends SimpleObjectWrapper {
        RestrictedWrapper() {
            super(Configuration.VERSION_2_3_29);
        }

        @Override
        protected TemplateModel handleUnknownType(Object value) throws TemplateModelException {
            if (value instanceof StringContent content) return new LegacyString(content);
            if (value instanceof DictionaryMetaData dictionary) return new LegacyDictionary(dictionary);
            return super.handleUnknownType(value);
        }
    }

    private static TemplateMethodModelEx noArgs(java.util.function.Supplier<String> action) {
        return arguments -> {
            if (!arguments.isEmpty()) throw new TemplateModelException("引数は使用できません");
            return new SimpleScalar(action.get());
        };
    }

    private record LegacyString(StringContent content) implements TemplateScalarModel, TemplateHashModel {
        @Override public String getAsString() { return content.toString(); }
        @Override public boolean isEmpty() { return false; }
        @Override public TemplateModel get(String key) {
            return switch (key) {
                case "ucc", "toUpperCamelCase" -> noArgs(content::ucc);
                case "d2bs", "replaceDot2Bs" -> noArgs(content::d2bs);
                default -> null;
            };
        }
    }

    private static String stringArg(java.util.List<?> arguments) throws TemplateModelException {
        if (arguments.size() != 1 || !(arguments.get(0) instanceof TemplateScalarModel s))
            throw new TemplateModelException("文字列の引数を1件指定してください");
        return s.getAsString();
    }

    private record LegacyDictionary(DictionaryMetaData dictionary) implements TemplateHashModel {
        @Override public boolean isEmpty() { return false; }
        @Override public TemplateModel get(String key) {
            return switch (key) {
                case "toUcc" -> (TemplateMethodModelEx) args -> new SimpleScalar(dictionary.toUcc(stringArg(args)));
                case "toLcc" -> (TemplateMethodModelEx) args -> new SimpleScalar(dictionary.toLcc(stringArg(args)));
                case "featureName" -> new SimpleScalar(dictionary.getFeatureName());
                case "getFeatureName" -> noArgs(dictionary::getFeatureName);
                default -> null;
            };
        }
    }
}
