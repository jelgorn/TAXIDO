package eu.taxido.backend;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.io.IOException;
import java.sql.Connection;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import javax.sql.DataSource;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.web.filter.OncePerRequestFilter;

/** Test-only SQL execution counter. Does not record SQL parameters or result values. */
final class SqlCounter extends OncePerRequestFilter implements BeanPostProcessor,Ordered {
    final AtomicInteger executions=new AtomicInteger();
    private final ThreadLocal<AtomicInteger> request=new ThreadLocal<>();
    private final Map<String,Totals> totals=new ConcurrentHashMap<>();
    private static final class Totals {
        final AtomicInteger requests=new AtomicInteger(),sql=new AtomicInteger(),max=new AtomicInteger();
    }
    Map<String,Map<String,Integer>> snapshot() {
        var result=new java.util.TreeMap<String,Map<String,Integer>>();
        totals.forEach((key,value)->result.put(key,Map.of("requests",value.requests.get(),"sql",value.sql.get(),"maxSql",value.max.get())));
        return result;
    }
    void reset() {totals.clear();executions.set(0);}
    @Override public int getOrder() {return Ordered.HIGHEST_PRECEDENCE;}
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws ServletException,IOException {
        request.set(new AtomicInteger());
        try {chain.doFilter(req,res);} finally {
            String path=req.getRequestURI().replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}","{id}");
            var total=totals.computeIfAbsent(req.getMethod()+" "+path+" "+res.getStatus(),ignored->new Totals());
            int count=request.get().get();total.requests.incrementAndGet();total.sql.addAndGet(count);total.max.accumulateAndGet(count,Math::max);
            request.remove();
        }
    }
    @Override public Object postProcessAfterInitialization(Object bean,String name) {
        if(!(bean instanceof DataSource source)) return bean;
        return new DelegatingDataSource(source) {
            @Override public Connection getConnection() throws SQLException {return wrap(super.getConnection());}
            @Override public Connection getConnection(String user,String password) throws SQLException {return wrap(super.getConnection(user,password));}
        };
    }
    private Connection wrap(Connection connection) {
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
            try {
                Object value=method.invoke(connection,args);
                if(value instanceof Statement statement) {
                    Class<?> contract=statement instanceof CallableStatement?CallableStatement.class:statement instanceof PreparedStatement?PreparedStatement.class:Statement.class;
                    return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{contract},(p,m,a)->{
                        if(m.getName().startsWith("execute") && request.get()!=null) {executions.incrementAndGet();request.get().incrementAndGet();}
                        try {return m.invoke(statement,a);} catch(InvocationTargetException failure) {throw failure.getCause();}
                    });
                }
                return value;
            } catch(InvocationTargetException failure) {throw failure.getCause();}
        });
    }
}
