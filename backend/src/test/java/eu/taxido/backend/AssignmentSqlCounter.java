package eu.taxido.backend;
import java.lang.reflect.*;
import java.sql.*;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
/** Test-only execution counter; never records SQL text, bindings or vehicle identifiers. */
final class AssignmentSqlCounter implements BeanPostProcessor {
    static final AtomicLong sql=new AtomicLong(),http=new AtomicLong();
    public Object postProcessAfterInitialization(Object bean,String name) {
        if(!name.equals("dataSource") || !(bean instanceof DataSource))return bean;
        return proxy(DataSource.class,bean);
    }
    private static Object proxy(Class<?> type,Object target) {
        return Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,args)->{
            // The timer-driven payment worker is not request load.
            if(target instanceof Statement && m.getName().startsWith("execute") && !Thread.currentThread().getName().startsWith("gopay-worker-"))sql.incrementAndGet();
            Object result;
            try {result=m.invoke(target,args);}catch(InvocationTargetException e){throw e.getCause();}
            if(result instanceof Connection)return proxy(Connection.class,result);
            if(result instanceof CallableStatement)return proxy(CallableStatement.class,result);
            if(result instanceof PreparedStatement)return proxy(PreparedStatement.class,result);
            if(result instanceof Statement)return proxy(Statement.class,result);
            return result;
        });
    }
}
