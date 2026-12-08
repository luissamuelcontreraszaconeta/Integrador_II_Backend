package com.exportrace.service;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Coordinador de serialización por lote para resolver de forma segura la concurrencia
 * entre anulación lógica documental, carga de nuevas versiones, certificación y despacho (OBS-RC4-01 / A2-10, A2-14).
 *
 * Debe ejecutarse ENVOLVIENDO el límite transaccional para garantizar que el commit en BD
 * se complete antes de que otro hilo concurrente sobre el mismo lote entre en la sección crítica.
 */
@Component
public class LotConcurrencyLockRegistry {

    private final ConcurrentHashMap<Long, ReentrantLock> lotLocks = new ConcurrentHashMap<>();

    public <T> T executeWithLotLock(Long lotId, Supplier<T> action) {
        if (lotId == null) {
            return action.get();
        }
        ReentrantLock lock = lotLocks.computeIfAbsent(lotId, id -> new ReentrantLock(true));
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }
}
