package uk.gov.hmcts.notify.core

fun errorMessage(e: Throwable): String = e.message?.takeIf { it.isNotEmpty() } ?: e.toString()
