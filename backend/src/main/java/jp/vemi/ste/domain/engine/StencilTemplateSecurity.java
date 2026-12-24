package jp.vemi.ste.domain.engine;

import java.io.IOException;
import freemarker.cache.StringTemplateLoader;
import freemarker.core.TemplateClassResolver;
import freemarker.template.*;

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
        cfg.setObjectWrapper(new SimpleObjectWrapper(Configuration.VERSION_2_3_29));
        return cfg;
    }

    /** Parse-only syntax check; no Java class resolution or external template loader. */
    public static void validate(String text) throws IOException {
        var cfg = configuration(new StringTemplateLoader());
        // Syntax validation operates on the grammar only. Do not build or return an executable
        // template from untrusted input in the authoring/save path.
        var context = Template.getPlainTextTemplate("stencil.ftl", "", cfg);
        new freemarker.core.FMParser(context, new java.io.StringReader(text), cfg).Root();
    }

}
