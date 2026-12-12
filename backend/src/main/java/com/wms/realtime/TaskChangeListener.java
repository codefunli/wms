package com.wms.realtime;

import com.wms.task.domain.WarehouseTask;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;
import org.springframework.stereotype.Component;

/**
 * Tasks are created and moved by many services (receiving, waves, counts, replenishment, the task screens). Listening
 * at the Hibernate level catches every insert and update of a task without each of them remembering to publish.
 */
@Component
public class TaskChangeListener implements PostInsertEventListener, PostUpdateEventListener {

    private final EntityManagerFactory emf;
    private final RealtimePublisher publisher;

    public TaskChangeListener(EntityManagerFactory emf, RealtimePublisher publisher) {
        this.emf = emf;
        this.publisher = publisher;
    }

    @PostConstruct
    void register() {
        EventListenerRegistry registry = emf.unwrap(SessionFactoryImplementor.class).getServiceRegistry()
                .getService(EventListenerRegistry.class);
        registry.appendListeners(EventType.POST_INSERT, this);
        registry.appendListeners(EventType.POST_UPDATE, this);
    }

    @Override
    public void onPostInsert(PostInsertEvent event) {
        if (event.getEntity() instanceof WarehouseTask t) {
            publisher.taskChanged(t.getWarehouseId(), t.getId());
        }
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        if (event.getEntity() instanceof WarehouseTask t) {
            publisher.taskChanged(t.getWarehouseId(), t.getId());
        }
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        return false;
    }
}
