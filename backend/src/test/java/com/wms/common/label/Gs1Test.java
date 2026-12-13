package com.wms.common.label;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class Gs1Test {

    @Test
    void buildsAndParsesHumanReadable() {
        String hr = Gs1.humanReadable("08934567000123".substring(0, 13) + Gs1.checkDigit("0893456700012"), "SKU-1", "L2611",
                LocalDate.of(2027, 11, 30), 48);
        assertThat(hr).startsWith("(01)0893456700012").contains("(17)271130(37)48(10)L2611");
        Gs1.Parsed p = Gs1.parse(hr);
        assertThat(p.lot()).isEqualTo("L2611");
        assertThat(p.expiry()).isEqualTo(LocalDate.of(2027, 11, 30));
        assertThat(p.count()).isEqualTo(48);
    }

    @Test
    void parsesScannerOutputWithGroupSeparators() {
        // ]C1 prefix, variable-length lot terminated by GS, then count
        Gs1.Parsed p = Gs1.parse("]C10108934567000120" + "10ABC12" + Gs1.GS + "37" + "12" + Gs1.GS + "17270100");
        assertThat(p.gtin()).isEqualTo("08934567000120");
        assertThat(p.lot()).isEqualTo("ABC12");
        assertThat(p.count()).isEqualTo(12);
        // DD = 00 means the last day of the month
        assertThat(p.expiry()).isEqualTo(LocalDate.of(2027, 1, 31));
    }

    @Test
    void validatesGtinCheckDigitAndRejectsPlainCodes() {
        int check = Gs1.checkDigit("0893456700012");
        String ean13 = "893456700012" + check;
        assertThat(Gs1.gtin14(ean13)).isEqualTo("0" + ean13);
        assertThat(Gs1.gtin14("893456700012" + (check + 1) % 10)).isNull();
        assertThat(Gs1.gtin14("SKU-001")).isNull();
        assertThat(Gs1.parse(ean13)).isNull();
        assertThat(Gs1.humanReadable(null, "SKU-1", null, null, null)).isEqualTo("(240)SKU-1");
    }
}
