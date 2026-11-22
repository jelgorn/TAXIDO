package eu.taxido.backend;

import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.testcontainers.core.CreateContainerCmdModifier;

/** Testcontainers SPI, test JAR only. D1 also confines the Ryuk control port to loopback. */
public final class D1LoopbackContainers implements CreateContainerCmdModifier {
    @Override public CreateContainerCmd modify(CreateContainerCmd command) {
        if(!"yes".equals(System.getenv("TAXIDO_D1_TECH"))) return command;
        var bindings=command.getHostConfig().getPortBindings();
        if(bindings!=null) {
            var loopback=new java.util.ArrayList<PortBinding>();
            bindings.getBindings().forEach((port,values)->{
                if(values!=null) for(var binding:values)
                    loopback.add(new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1",
                        binding.getHostPortSpec()==null || binding.getHostPortSpec().isBlank()?0:Integer.parseInt(binding.getHostPortSpec())),port));
            });
            command.getHostConfig().withPortBindings(loopback);
        }
        return command;
    }
}
