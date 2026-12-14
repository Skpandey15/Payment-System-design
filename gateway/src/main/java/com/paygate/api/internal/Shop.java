package com.paygate.api.internal;

/**
 * The shop that proved itself with its secret key. A controller method that declares
 * this parameter cannot be reached without one; put it first.
 */
record Shop(long id) {
}
