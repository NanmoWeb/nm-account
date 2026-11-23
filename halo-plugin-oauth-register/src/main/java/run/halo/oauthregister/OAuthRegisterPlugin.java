package run.halo.oauthregister;

import static run.halo.app.extension.index.IndexAttributeFactory.simpleAttribute;

import org.springframework.stereotype.Component;
import run.halo.app.extension.Scheme;
import run.halo.app.extension.SchemeManager;
import run.halo.app.extension.index.IndexSpec;
import run.halo.app.plugin.BasePlugin;
import run.halo.app.plugin.PluginContext;
import run.halo.oauthregister.extension.OAuthBinding;

@Component
public class OAuthRegisterPlugin extends BasePlugin {

    private final SchemeManager schemeManager;

    public OAuthRegisterPlugin(PluginContext context, SchemeManager schemeManager) {
        super(context);
        this.schemeManager = schemeManager;
    }

    @Override
    public void start() {
        schemeManager.register(OAuthBinding.class, indexSpecs -> {
            indexSpecs.add(new IndexSpec()
                .setName("spec.haloUsername")
                .setUnique(false)
                .setIndexFunc(simpleAttribute(
                    OAuthBinding.class,
                    binding -> binding.getSpec() == null ? null
                        : binding.getSpec().getHaloUsername()
                )));
            indexSpecs.add(new IndexSpec()
                .setName("spec.oauthUserId")
                .setUnique(false)
                .setIndexFunc(simpleAttribute(
                    OAuthBinding.class,
                    binding -> binding.getSpec() == null
                        || binding.getSpec().getOauthUserId() == null ? null
                        : String.valueOf(binding.getSpec().getOauthUserId())
                )));
            indexSpecs.add(new IndexSpec()
                .setName("spec.oauthUsername")
                .setUnique(false)
                .setIndexFunc(simpleAttribute(
                    OAuthBinding.class,
                    binding -> binding.getSpec() == null ? null
                        : binding.getSpec().getOauthUsername()
                )));
        });
    }

    @Override
    public void stop() {
        try {
            Scheme scheme = schemeManager.get(OAuthBinding.class);
            if (scheme != null) {
                schemeManager.unregister(scheme);
            }
        } catch (Exception ignored) {
        }
    }
}
