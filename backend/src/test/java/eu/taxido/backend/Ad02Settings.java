package eu.taxido.backend;

import java.util.HashMap;
import java.util.Map;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

public final class Ad02Settings {
    private Ad02Settings() { }
    public static AutomaticDispatchSettings settings(Map<String,String> overrides) {
        var values=new HashMap<String,String>();values.put("enabled","true");values.put("api-key","isolated-ad02-key-no-access");values.put("isolated-test","true");values.putAll(overrides);
        var source=new HashMap<String,Object>();values.forEach((key,value)->source.put("taxido.dispatch.automatic."+key,value));
        return new Binder(new MapConfigurationPropertySource(source)).bind("taxido.dispatch.automatic",Bindable.of(AutomaticDispatchSettings.class)).get();
    }
}
