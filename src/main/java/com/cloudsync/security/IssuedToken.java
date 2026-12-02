package com.cloudsync.security;

/** A freshly signed access token and its lifetime in seconds. */
public record IssuedToken(String value, long expiresInSeconds) {

    @Override
    public String toString() {
        return "IssuedToken[value=***, expiresInSeconds=" + expiresInSeconds + "]";
    }
}
