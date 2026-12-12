package com.wms.outbound.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.common.web.Versions;
import com.wms.inventory.domain.StockStatus;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.ZoneRepository;
import com.wms.outbound.domain.OutboundOrder;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.Reservation;
import com.wms.outbound.domain.ReservationStatus;
import com.wms.outbound.domain.Wave;
import com.wms.outbound.domain.WaveStatus;
import com.wms.outbound.repository.OutboundOrderRepository;
import com.wms.outbound.repository.WaveRepository;
import com.wms.outbound.web.OutboundDtos.ReleaseResult;
import com.wms.outbound.web.OutboundDtos.WaveView;
import com.wms.system.service.SettingsService;
import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import com.wms.task.domain.WarehouseTaskStatus;
import com.wms.task.repository.WarehouseTaskRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pick waves (design doc 8.6): orders are grouped, then released as PICK tasks created in walk order, so the
 * task queue (priority, id) hands them out along a serpentine path: odd aisles walked forward, even aisles back.
 */
@Service
@Transactional
public class WaveService {

    public static final String REF_TYPE = "OUTBOUND_ORDER";

    private final WaveRepository waves;
    private final OutboundOrderRepository orderRepo;
    private final OutboundOrderService orders;
    private final AllocationService allocation;
    private final WarehouseTaskRepository tasks;
    private final LocationRepository locations;
    private final ZoneRepository zones;
    private final SettingsService settings;
    private final DocumentNumberService numbers;
    private final Messages messages;
    private final org.springframework.context.ApplicationEventPublisher events;

    public WaveService(WaveRepository waves, OutboundOrderRepository orderRepo, OutboundOrderService orders,
                       AllocationService allocation, WarehouseTaskRepository tasks, LocationRepository locations,
                       ZoneRepository zones, SettingsService settings, DocumentNumberService numbers, Messages messages,
                       org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.waves = waves;
        this.orderRepo = orderRepo;
        this.orders = orders;
        this.allocation = allocation;
        this.tasks = tasks;
        this.locations = locations;
        this.zones = zones;
        this.settings = settings;
        this.numbers = numbers;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public Page<Wave> search(Long warehouseId, WaveStatus status, Pageable pageable) {
        CurrentUser.requireWarehouse(warehouseId);
        return waves.findAll(Specs.<Wave>eq("warehouseId", warehouseId).and(Specs.eq("status", status)), pageable);
    }

    @Transactional(readOnly = true)
    public Wave get(Long id) {
        Wave w = waves.findById(id).orElseThrow(() -> ApiException.notFound("wave", id));
        CurrentUser.requireWarehouse(w.getWarehouseId());
        return w;
    }

    /** Groups ALLOCATED orders of one warehouse that are not in another wave yet. */
    public Wave create(Long warehouseId, List<Long> orderIds) {
        CurrentUser.requireWarehouse(warehouseId);
        int max = settings.number(SettingsService.WAVE_MAX_ORDERS, warehouseId, BigDecimal.valueOf(30)).intValue();
        if (orderIds.size() > max) {
            throw new ApiException(ErrorCode.BULK_LIMIT_EXCEEDED, orderIds.size(), max);
        }
        Wave w = new Wave();
        w.setWaveNo(numbers.next("DS"));
        w.setWarehouseId(warehouseId);
        w.setStatus(WaveStatus.PLANNED);
        w = waves.saveAndFlush(w);
        for (Long id : new TreeSet<>(orderIds)) {
            OutboundOrder o = orders.lock(id);
            if (!o.getWarehouseId().equals(warehouseId)) {
                throw new ApiException(ErrorCode.INVALID_STATE,
                        messages.get("state.orderOtherWarehouse", o.getOrderNo(), warehouseId));
            }
            if (o.getStatus() != OutboundOrderStatus.ALLOCATED || o.getWaveId() != null) {
                throw orders.stateError(o);
            }
            o.setWaveId(w.getId());
        }
        return w;
    }

    /** Creates the PICK tasks of every order in the wave and moves the orders to PICKING. */
    public ReleaseResult release(Long waveId, Long version) {
        Wave w = get(waveId);
        Versions.check(version, w.getVersion());
        if (w.getStatus() != WaveStatus.PLANNED) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.waveStatus", w.getWaveNo(), w.getStatus()));
        }
        Location pack = packingLocation(w.getWarehouseId());
        List<OutboundOrder> os = orderRepo.findAll(Specs.<OutboundOrder>eq("waveId", w.getId()), Sort.by("priority", "id"));
        List<Pick> picks = new ArrayList<>();
        for (OutboundOrder listed : os) {
            OutboundOrder o = orders.lock(listed.getId());
            if (o.getStatus() != OutboundOrderStatus.ALLOCATED) {
                throw orders.stateError(o);
            }
            for (Reservation r : allocation.reservations(orders.lines(o.getId()), ReservationStatus.ACTIVE)) {
                if (allocation.openPickTasks(r.getId()).isEmpty()) {
                    picks.add(new Pick(o, r));
                }
            }
            o.setStatus(OutboundOrderStatus.PICKING);
        }
        List<Long> ids = new ArrayList<>();
        for (Pick p : route(picks)) {
            ids.add(createPickTask(p.order(), p.reservation(), pack.getId()).getId());
        }
        w.setStatus(WaveStatus.RELEASED);
        w.setReleasedAt(Instant.now());
        events.publishEvent(new com.wms.task.service.ReplenishmentDemandEvent(w.getWarehouseId()));
        return new ReleaseResult(w.getId(), w.getWaveNo(), ids.size(), ids);
    }

    /** Order-level picking: a wave of one order, released at once. */
    public ReleaseResult releaseOrder(Long orderId, Long version) {
        OutboundOrder o = orders.lockChecked(orderId, version, OutboundOrderStatus.ALLOCATED);
        Wave w;
        if (o.getWaveId() == null) {
            w = create(o.getWarehouseId(), List.of(o.getId()));
        } else {
            w = get(o.getWaveId());
        }
        waves.flush();
        return release(w.getId(), w.getVersion());
    }

    /** One PICK task per reservation, from its bin to the packing location. */
    public WarehouseTask createPickTask(OutboundOrder o, Reservation r, Long packLocationId) {
        WarehouseTask t = new WarehouseTask();
        t.setTaskNo(numbers.next("TS"));
        t.setWarehouseId(o.getWarehouseId());
        t.setTaskType(TaskType.PICK);
        t.setStatus(WarehouseTaskStatus.PENDING);
        t.setPriority(o.getPriority());
        t.setProductId(r.getProductId());
        t.setLotId(r.getLotId());
        t.setStockStatus(StockStatus.AVAILABLE);
        t.setFromLocationId(r.getLocationId());
        t.setToLocationId(packLocationId);
        t.setQty(r.getQty());
        t.setDoneQty(BigDecimal.ZERO);
        t.setReservationId(r.getId());
        t.setRefType(REF_TYPE);
        t.setRefId(o.getId());
        return tasks.save(t);
    }

    /** The packing / staging location picks are brought to: setting outbound.packingLocationCode. */
    public Location packingLocation(Long warehouseId) {
        String code = settings.text(SettingsService.OUT_PACKING_LOCATION_CODE, warehouseId, "PACK-01");
        return locations.findOne(Specs.<Location>eq("warehouseId", warehouseId).and(Specs.eq("code", code)))
                .orElseThrow(() -> new ApiException(ErrorCode.INVALID_STATE, messages.get("state.noPackingLocation", code)));
    }

    /** Marks the wave COMPLETED once none of its orders is still allocated or being picked. */
    public void completeIfDone(Long waveId) {
        if (waveId == null) {
            return;
        }
        Wave w = waves.findById(waveId).orElseThrow();
        if (w.getStatus() != WaveStatus.RELEASED) {
            return;
        }
        boolean busy = orderRepo.exists(Specs.<OutboundOrder>eq("waveId", waveId)
                .and((r, q, cb) -> r.get("status").in(OutboundOrderStatus.ALLOCATED, OutboundOrderStatus.PICKING)));
        if (!busy) {
            w.setStatus(WaveStatus.COMPLETED);
        }
    }

    @Transactional(readOnly = true)
    public WaveView view(Wave w, boolean withOrders) {
        List<OutboundOrder> os = orderRepo.findAll(Specs.<OutboundOrder>eq("waveId", w.getId()), Sort.by("priority", "id"));
        List<WarehouseTask> ts = tasks.findAll(Specs.<WarehouseTask>eq("refType", REF_TYPE).and(Specs.eq("taskType", TaskType.PICK))
                .and((r, q, cb) -> os.isEmpty() ? cb.disjunction() : r.get("refId").in(os.stream().map(OutboundOrder::getId).toList())));
        long live = ts.stream().filter(t -> t.getStatus() != WarehouseTaskStatus.CANCELLED).count();
        long done = ts.stream().filter(t -> t.getStatus() == WarehouseTaskStatus.DONE).count();
        return new WaveView(w.getId(), w.getWaveNo(), w.getWarehouseId(), w.getStatus(), w.getVersion(), w.getReleasedAt(),
                w.getCreatedAt(), os.size(), (int) live, (int) done, withOrders ? os.stream().map(orders::summary).toList() : List.of());
    }

    record Pick(OutboundOrder order, Reservation reservation) {
    }

    /**
     * Serpentine walk: zone, then aisle; inside odd aisles (1st, 3rd, ... in sort order) by walk sequence
     * ascending, inside even aisles descending, so the picker never walks back down an aisle.
     */
    List<Pick> route(List<Pick> picks) {
        Map<Long, Location> locs = new HashMap<>();
        locations.findAllById(picks.stream().map(p -> p.reservation().getLocationId()).distinct().toList())
                .forEach(l -> locs.put(l.getId(), l));
        Map<Long, String> zoneCode = new HashMap<>();
        zones.findAllById(locs.values().stream().map(Location::getZoneId).distinct().toList())
                .forEach(z -> zoneCode.put(z.getId(), z.getCode()));
        Comparator<Location> inAisle = Comparator.comparing((Location l) -> l.getPickSequence() == null ? Integer.MAX_VALUE : l.getPickSequence())
                .thenComparing(l -> nz(l.getRack())).thenComparing(l -> nz(l.getLevel())).thenComparing(l -> nz(l.getBin()))
                .thenComparing(Location::getCode);
        List<String> aisleOrder = locs.values().stream().map(l -> zoneCode.get(l.getZoneId()) + "|" + nz(l.getAisle()))
                .distinct().sorted().toList();
        return picks.stream().sorted((a, b) -> {
            Location la = locs.get(a.reservation().getLocationId());
            Location lb = locs.get(b.reservation().getLocationId());
            int ia = aisleOrder.indexOf(zoneCode.get(la.getZoneId()) + "|" + nz(la.getAisle()));
            int ib = aisleOrder.indexOf(zoneCode.get(lb.getZoneId()) + "|" + nz(lb.getAisle()));
            if (ia != ib) {
                return Integer.compare(ia, ib);
            }
            int c = inAisle.compare(la, lb);
            c = ia % 2 == 0 ? c : -c;
            return c != 0 ? c : Long.compare(a.reservation().getId(), b.reservation().getId());
        }).toList();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

}
