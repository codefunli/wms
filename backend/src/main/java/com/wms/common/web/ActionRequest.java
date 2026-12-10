package com.wms.common.web;

/** Body of document actions (confirm, cancel, close, claim…); version is optional but recommended. */
public record ActionRequest(Long version) {
}
