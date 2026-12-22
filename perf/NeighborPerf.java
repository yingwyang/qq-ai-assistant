package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.kb.*;
import com.qqai.repository.MessageRepository;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import org.hibernate.Session;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static com.qqai.service.PerfDb.*;

/** Exercise the project's expander and actual repository JPQL against MySQL. No LLM or network APIs. */
final class NeighborPerf {
    private final Session session;
    private final KbNeighborhoodExpander expander;
    private final String group, account;
    private final List<List<KbSnippet>> batches = new ArrayList<>();
    private final Map<Integer, List<List<KbSnippet>>> expected = new HashMap<>();
    private int rows, queries, limit, requested;
    private boolean audit;

    NeighborPerf(PerfDb p, Session session) throws Exception {
        this.session = session;
        session.setDefaultReadOnly(true);
        try (Statement s = p.db.createStatement(); ResultSet r = s.executeQuery("""
                SELECT group_id,self_qq,COUNT(*) n FROM messages
                WHERE deleted=0 AND archived=0 AND recalled=0 AND self_qq IS NOT NULL AND self_qq<>''
                GROUP BY group_id,self_qq ORDER BY n DESC,group_id,self_qq LIMIT 1""")) {
            require(r.next(), "Empty scope");
            group = r.getString(1);
            account = r.getString(2);
        }
        List<KbSnippet> all = new ArrayList<>();
        try (PreparedStatement s = p.db.prepareStatement("""
                SELECT m.id,m.send_time FROM messages m
                WHERE m.group_id=? AND m.self_qq=? AND m.deleted=0 AND m.archived=0 AND m.recalled=0
                AND m.send_time IS NOT NULL AND EXISTS(SELECT 1 FROM message_embedding e WHERE e.message_id=m.id)
                ORDER BY m.send_time,m.id""")) {
            s.setString(1,group);
            s.setString(2,account);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) all.add(new KbSnippet(r.getLong(1),r.getObject(2,LocalDateTime.class),"s","anchor",1.0));
            }
        }
        require(all.size() >= 100, "Insufficient sample");
        for (int i=0; i<20; i++) {
            List<KbSnippet> anchors = new ArrayList<>();
            for (int j=0; j<5; j++) anchors.add(all.get((2*(i+20*j)+1)*all.size()/200));
            batches.add(List.copyOf(anchors));
        }
        emit(Map.of("type","scope","eligible",all.size(),"anchors",100,"inputHash",hash(batches.toString())));
        // Only replace Spring's dispatch for these two methods. Bind the source @Query, fully hydrate Message.
        MessageRepository repo = (MessageRepository) Proxy.newProxyInstance(MessageRepository.class.getClassLoader(),
                new Class<?>[]{MessageRepository.class}, (proxy,method,args) -> {
                    boolean before = method.getName().equals("findValidNeighborsBeforeBySelfQq");
                    require(before || method.getName().equals("findValidNeighborsAfterBySelfQq"), "Unexpected repository method");
                    Pageable page = (Pageable) args[4];
                    require((page.getPageSize()==2 || page.getPageSize()==6) && page.getOffset()==0, "Unexpected page");
                    if (requested == 0) requested = page.getPageSize();
                    require(requested == page.getPageSize(), "Inconsistent source page size");
                    var values = session.createQuery(method.getAnnotation(Query.class).value(), Message.class)
                            .setParameter("groupId",args[0]).setParameter("selfQq",args[1])
                            .setParameter("anchorTime",args[2]).setParameter("anchorId",args[3])
                            .setMaxResults(limit).getResultList();
                    if (audit) {
                        LocalDateTime time = (LocalDateTime)args[2];
                        long id = (Long)args[3];
                        for (Message m : values) {
                            require(group.equals(m.getGroupId()) && account.equals(m.getSelfQq())
                                    && !m.isRecalled() && !m.isDeleted() && !m.isArchived(), "Scope mismatch");
                            int cmp = m.getSendTime().compareTo(time);
                            if (cmp == 0) cmp = m.getId().compareTo(id);
                            require(before ? cmp < 0 : cmp > 0, "Direction or ordering mismatch");
                            time = m.getSendTime();
                            id = m.getId();
                        }
                    }
                    queries++;
                    rows += values.size();
                    return values;
                });
        expander = new KbNeighborhoodExpander(repo,new KbProperties());
    }

    private void run(int k, int round, String side) throws Exception {
        limit = side.equals("A") ? 6 : 2;
        audit = round < 0;
        queries = rows = 0;
        double[] times = new double[batches.size()*12];
        List<List<KbSnippet>> outputs = new ArrayList<>();
        long startMs = System.currentTimeMillis();
        for (int i=0;i<times.length;i++) {
            session.clear();
            var anchors = batches.get(i % batches.size()).subList(0,k);
            long start = System.nanoTime();
            var result = expander.expand(group,account,anchors);
            times[i] = ms(start);
            require(result.size()==k && queries==(i+1)*k*2, "Query failed or anchor lost");
            outputs.add(result);
            outputs.add(KbNeighborhoodExpander.flattenEvidence(result));
        }
        long endMs = System.currentTimeMillis();
        require(rows > 0 && rows <= queries*limit, "Unexpected row count");
        var oracle = expected.putIfAbsent(k,outputs);
        require(oracle == null || oracle.equals(outputs), "Neighbor or citation mismatch");
        emit(Map.of("type","expand","round",round,"side",side,"k",k,"timesMs",times,
                "queries",queries,"rows",rows,"hash",hash(outputs.toString()),"startMs",startMs,"endMs",endMs));
    }

    public static void main(String[] args) throws Exception {
        try (PerfDb p = new PerfDb(args)) {
            p.db.setReadOnly(true);
            var config = new Configuration().addAnnotatedClass(Message.class)
                    .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy());
            config.getProperties().put("hibernate.connection.datasource",new SingleConnectionDataSource(p.db,true));
            try (var factory = config.buildSessionFactory(); var session = factory.openSession()) {
                var test = new NeighborPerf(p,session);
                for (int round=-2; round<=24; round++) {
                    for (int k : round%2==0 ? List.of(3,5) : List.of(5,3)) {
                        for (String side : round%2==0 ? List.of("B","A") : List.of("A","B")) {
                            test.run(k,round,side);
                        }
                    }
                }
                emit(Map.of("type","checked","requested",test.requested,"equivalent",true));
                System.out.println("CHECK neighbor and citation equality across both K and all trials");
            }
        }
    }
}
