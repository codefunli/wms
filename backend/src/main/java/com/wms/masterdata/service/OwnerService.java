package com.wms.masterdata.service;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.masterdata.domain.Owner;
import com.wms.masterdata.repository.OwnerRepository;
import com.wms.masterdata.web.OwnerDtos.OwnerRequest;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Clients (stock owners) of a 3PL warehouse (design doc 8.32). Every product, supplier, customer and document belongs
 * to one owner; a warehouse with a single client simply has one owner, and requests may then leave the owner out.
 */
@Service
public class OwnerService {

    private final OwnerRepository owners;
    private final JdbcTemplate jdbc;
    private final Messages messages;
    private final Map<Long, String> codes = new ConcurrentHashMap<>();

    public OwnerService(OwnerRepository owners, JdbcTemplate jdbc, Messages messages) {
        this.owners = owners;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public List<Owner> list(String q, Boolean isActive) {
        String text = q == null || q.isBlank() ? null : q.trim().toLowerCase(Locale.ROOT);
        return owners.findAll(Sort.by("code")).stream()
                .filter(o -> isActive == null || isActive.equals(o.getIsActive()))
                .filter(o -> text == null || o.getCode().toLowerCase(Locale.ROOT).contains(text)
                        || o.getName().toLowerCase(Locale.ROOT).contains(text))
                .toList();
    }

    @Transactional(readOnly = true)
    public Owner get(Long id) {
        return owners.findById(id).orElseThrow(() -> ApiException.notFound("owner", id));
    }

    @Transactional
    public Owner save(Long id, OwnerRequest req) {
        Owner o = id == null ? new Owner() : get(id);
        if (id != null && req.version() != null && !req.version().equals(o.getVersion())) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT);
        }
        String code = req.code().trim().toUpperCase(Locale.ROOT);
        // The code is how clients' systems and documents name the owner: it is fixed once created
        if (id != null && !code.equals(o.getCode())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ownerCodeFixed", o.getCode()));
        }
        if (jdbc.queryForObject("select count(*) from owners where upper(code) = ? and id is distinct from ?", Integer.class, code, id) > 0) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        o.setCode(code);
        o.setName(req.name().trim());
        o.setTaxCode(blank(req.taxCode()));
        o.setPhone(blank(req.phone()));
        o.setEmail(blank(req.email()));
        o.setAddress(blank(req.address()));
        o.setNote(blank(req.note()));
        o.setIsActive(req.isActive() == null || req.isActive());
        Owner saved = owners.save(o);
        codes.clear();
        return saved;
    }

    /** Only an owner nothing refers to yet; otherwise deactivate it. */
    @Transactional
    public void delete(Long id) {
        Owner o = get(id);
        Integer used = jdbc.queryForObject("""
                select (select count(*) from products where owner_id = ?) + (select count(*) from partners where owner_id = ?)
                     + (select count(*) from inbound_orders where owner_id = ?) + (select count(*) from outbound_orders where owner_id = ?)
                     + (select count(*) from api_clients where owner_id = ?)""", Integer.class, id, id, id, id, id);
        if (used != null && used > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ownerInUse", o.getCode()));
        }
        owners.delete(o);
        codes.clear();
    }

    /**
     * The owner a request acts for. Left out, it is the only active owner; with several owners the request must name
     * one. An inactive owner takes no new data.
     */
    @Transactional(readOnly = true)
    public Long resolve(Long requested) {
        if (requested != null) {
            Owner o = get(requested);
            if (!Boolean.TRUE.equals(o.getIsActive())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ownerInactive", o.getCode()));
            }
            return o.getId();
        }
        List<Long> active = jdbc.queryForList("select id from owners where is_active order by id limit 2", Long.class);
        if (active.size() != 1) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ownerRequired"));
        }
        return active.get(0);
    }

    /**
     * The one owner all these products belong to; it must match the owner the document names, if it names one.
     * Goods of two owners never share a document.
     */
    @Transactional(readOnly = true)
    public Long ownerOf(Collection<Long> productIds, Long requested) {
        List<Map<String, Object>> rows = productIds.isEmpty() ? List.of() : jdbc.queryForList(
                "select distinct p.owner_id, o.code from products p join owners o on o.id = p.owner_id where p.id in ("
                        + String.join(",", productIds.stream().map(x -> "?").toList()) + ")", productIds.toArray());
        Long target = requested;
        if (target == null && rows.size() == 1) {
            target = ((Number) rows.get(0).get("owner_id")).longValue();
        }
        if (target == null) {
            return resolve(null);
        }
        for (Map<String, Object> r : rows) {
            if (((Number) r.get("owner_id")).longValue() != target) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ownerMismatch", r.get("code"), code(target)));
            }
        }
        return requested == null ? target : resolve(requested);
    }

    /** A supplier or customer on a document must be the document owner's own; carriers (no owner) serve everyone. */
    public void checkPartner(Long partnerId, Long ownerId) {
        if (partnerId == null) {
            return;
        }
        List<Map<String, Object>> p = jdbc.queryForList("select code, owner_id from partners where id = ?", partnerId);
        if (p.isEmpty()) {
            throw ApiException.notFound("partner", partnerId);
        }
        Object owner = p.get(0).get("owner_id");
        if (owner != null && ((Number) owner).longValue() != ownerId) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.partnerOtherOwner", p.get(0).get("code"), code(ownerId)));
        }
    }

    /** Owner of each product, for splitting work that spans owners (such as count differences). */
    public Map<Long, Long> ownersOf(Collection<Long> productIds) {
        Map<Long, Long> out = new java.util.HashMap<>();
        if (!productIds.isEmpty()) {
            jdbc.query("select id, owner_id from products where id = any(?)",
                    rs -> { out.put(rs.getLong(1), rs.getLong(2)); }, (Object) productIds.toArray(Long[]::new));
        }
        return out;
    }

    /**
     * The sender printed on shipping documents: in a warehouse serving several owners the goods leave in the owner's
     * name ("Owner · Warehouse"); with a single owner the warehouse alone, as before.
     */
    @Transactional(readOnly = true)
    public String sender(Long ownerId, String warehouseName) {
        Integer n = jdbc.queryForObject("select count(*) from owners", Integer.class);
        if (ownerId == null || n == null || n < 2) {
            return warehouseName;
        }
        return jdbc.queryForObject("select name from owners where id = ?", String.class, ownerId) + " · " + warehouseName;
    }

    /** The owner's code, for documents and messages; codes never change, so they are cached. */
    public String code(Long ownerId) {
        if (ownerId == null) {
            return null;
        }
        return codes.computeIfAbsent(ownerId, id -> jdbc.queryForObject("select code from owners where id = ?", String.class, id));
    }

    /** Serialises barcode checks of one owner, so two requests cannot both take the same code. */
    public void lockBarcodes(Long ownerId) {
        jdbc.queryForObject("select pg_advisory_xact_lock(4712, ?::int)", Object.class, ownerId.intValue());
    }

    /** A barcode names one unit of one product of the owner: no other product of the owner nor any of its pack units has it. */
    public boolean barcodeTaken(Long ownerId, String barcode, Long productId) {
        Long n = jdbc.queryForObject("""
                select (select count(*) from products where owner_id = ? and barcode = ? and id is distinct from ?)
                     + (select count(*) from product_uoms u join products p on p.id = u.product_id
                        where p.owner_id = ? and u.barcode = ? and u.product_id is distinct from ?)""",
                Long.class, ownerId, barcode, productId, ownerId, barcode, productId);
        return n != null && n > 0;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
