package com.wms.common.label;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** format=pdf (inline, opens in a browser tab) or format=zpl (download, sent raw to a Zebra printer). */
public enum LabelFormat {
    PDF, ZPL;

    public static LabelFormat of(String s) {
        try {
            return valueOf(s.trim().toUpperCase());
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, 1);
        }
    }

    public ResponseEntity<byte[]> respond(String baseName, Supplier<byte[]> pdf, Supplier<String> zpl) {
        boolean isPdf = this == PDF;
        byte[] body = isPdf ? pdf.get() : zpl.get().getBytes(StandardCharsets.UTF_8);
        ContentDisposition cd = (isPdf ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(baseName + (isPdf ? ".pdf" : ".zpl")).build();
        return ResponseEntity.ok()
                .contentType(isPdf ? MediaType.APPLICATION_PDF : new MediaType("text", "plain", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .body(body);
    }
}
