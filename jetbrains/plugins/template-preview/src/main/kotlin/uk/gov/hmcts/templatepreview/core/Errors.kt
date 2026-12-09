package uk.gov.hmcts.templatepreview.core

fun errorMessage(error: Throwable): String = error.message ?: error.toString()
