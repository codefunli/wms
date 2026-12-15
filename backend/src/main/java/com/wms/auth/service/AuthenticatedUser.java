package com.wms.auth.service;

import java.util.Set;

/**
 * Principal stored in the security context for the duration of one request.
 *
 * @param warehouseIds  warehouses from user_warehouses
 * @param allWarehouses true for ADMIN, who may operate in every warehouse
 * @param ownerId       set for an API client bound to one owner and for a client portal user: they see and create
 *                      only that owner's data
 */
public record AuthenticatedUser(Long id, String username, Set<String> permissions,
                                Set<Long> warehouseIds, boolean allWarehouses, Long ownerId) {

    /** Warehouse staff: not bound to an owner. */
    public AuthenticatedUser(Long id, String username, Set<String> permissions, Set<Long> warehouseIds, boolean allWarehouses) {
        this(id, username, permissions, warehouseIds, allWarehouses, null);
    }

    public boolean canAccessWarehouse(Long warehouseId) {
        return allWarehouses || warehouseIds.contains(warehouseId);
    }
}
