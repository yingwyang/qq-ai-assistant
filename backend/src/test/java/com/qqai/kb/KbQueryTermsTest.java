package com.qqai.kb;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KbQueryTermsTest {

    @Test
    void extractsContentWordsFromChineseQuestion() {
        List<String> terms = KbQueryTerms.extract("上次说的部署方案定了吗", 5);

        assertTrue(terms.contains("部署"), "应抽出「部署」: " + terms);
        assertTrue(terms.contains("方案"), "应抽出「方案」: " + terms);
        assertFalse(terms.contains("上次"), "指代词不应作为检索词");
        assertFalse(terms.contains("说的"), "虚词二元组不应作为检索词");
        assertTrue(terms.size() <= 5);
    }

    @Test
    void keepsLatinAndDigits() {
        List<String> terms = KbQueryTerms.extract("8081 端口报错怎么修", 5);

        assertTrue(terms.contains("8081"), "应保留端口号: " + terms);
        assertTrue(terms.contains("端口"), "应抽出「端口」: " + terms);
    }

    @Test
    void blankQueryYieldsNothing() {
        assertEquals(List.of(), KbQueryTerms.extract("   ", 5));
        assertEquals(List.of(), KbQueryTerms.extract(null, 5));
    }
}
