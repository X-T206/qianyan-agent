package com.shanyangcode.infinitechatagent.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.support.TransactionTemplate;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.JedisPooled;

import javax.sql.DataSource;

@Configuration
@PropertySource("classpath:group-defaults.properties")
public class GroupModuleConfig {

    @Bean(name = "groupDataSource", destroyMethod = "close")
    public HikariDataSource groupDataSource(
            @Value("${group.jdbc-url:jdbc:postgresql://${pgvector.host}:${pgvector.port}/${pgvector.database}}") String url,
            @Value("${group.database-user:${pgvector.user}}") String user,
            @Value("${group.database-password:${pgvector.password}}") String password) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(user);
        dataSource.setPassword(password);
        dataSource.setPoolName("group-pool");
        dataSource.setMaximumPoolSize(8);
        dataSource.setMinimumIdle(1);
        dataSource.setConnectionTimeout(10_000);
        return dataSource;
    }

    @Bean("groupJdbcTemplate")
    public JdbcTemplate groupJdbcTemplate(@Qualifier("groupDataSource") DataSource dataSource) {
        new ResourceDatabasePopulator(new ClassPathResource("db/group-schema.sql")).execute(dataSource);
        return new JdbcTemplate(dataSource);
    }

    @Bean("groupTransactionTemplate")
    public TransactionTemplate groupTransactionTemplate(@Qualifier("groupDataSource") DataSource dataSource) {
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Bean(name = "groupRedis", destroyMethod = "close")
    public JedisPooled groupRedis(@Value("${spring.data.redis.host}") String host,
                                  @Value("${spring.data.redis.port}") int port,
                                  @Value("${spring.data.redis.password:}") String password,
                                  @Value("${group.redis-database:0}") int database) {
        var client = DefaultJedisClientConfig.builder().connectionTimeoutMillis(5_000).socketTimeoutMillis(5_000).database(database);
        if (!password.isBlank()) {
            client.password(password);
        }
        return new JedisPooled(new HostAndPort(host, port), client.build());
    }

    @Bean("groupExecutor")
    public ThreadPoolTaskExecutor groupExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("group-agent-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(15);
        return executor;
    }

    @Bean("groupModelExecutor")
    public ThreadPoolTaskExecutor groupModelExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2); executor.setMaxPoolSize(4); executor.setQueueCapacity(16);
        executor.setThreadNamePrefix("group-model-");
        return executor;
    }
}
