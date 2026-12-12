package com.cloudvault.sharing.dto;

/**
 * The answer to creating a share. {@code token} is present only for a link share and only in this
 * response: the server keeps the hash and can never show the token again.
 */
public record CreateShareResponse(ShareDto share, String token) {}
