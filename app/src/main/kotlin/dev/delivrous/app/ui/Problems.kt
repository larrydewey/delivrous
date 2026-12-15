package dev.delivrous.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.delivrous.app.R
import dev.delivrous.app.data.Problem

/** The plain message for each reason an install stopped. */
fun problemRes(p: Problem): Int = when (p) {
    Problem.NO_DIGEST -> R.string.problem_no_digest
    Problem.NOT_STATED_SIGNER -> R.string.problem_not_stated_signer
    Problem.INDEX_UNTRUSTED -> R.string.problem_index_untrusted
    Problem.DIGEST_MISMATCH -> R.string.problem_digest_mismatch
    Problem.DOWNLOAD_FAILED -> R.string.problem_download_failed
    Problem.TOO_LARGE -> R.string.problem_too_large
    Problem.NOT_AN_APP -> R.string.problem_not_an_app
    Problem.BAD_SIGNATURE -> R.string.problem_bad_signature
    Problem.NO_BUILD_FOR_CPU -> R.string.problem_no_build_for_cpu
    Problem.NEEDS_NEWER_ANDROID -> R.string.problem_needs_newer_android
    Problem.WRONG_PACKAGE -> R.string.problem_wrong_package
    Problem.SPLIT_SIGNER -> R.string.problem_split_signer
    Problem.DOWNGRADE -> R.string.problem_downgrade
    Problem.NEEDS_CHOICE -> R.string.problem_needs_choice
    Problem.NO_RELEASE -> R.string.problem_no_release
    Problem.NOT_FOUND -> R.string.problem_not_found
    Problem.NEEDS_NEWER_GNEIST -> R.string.problem_needs_newer_gneist
    Problem.TOKEN_REFUSED -> R.string.problem_token_refused
    Problem.RATE_LIMITED -> R.string.problem_rate_limited
    Problem.OFFLINE -> R.string.problem_offline
    Problem.SOURCE_ERROR -> R.string.problem_source_error
    Problem.NO_PIN -> R.string.problem_no_pin
    Problem.TAMPERED -> R.string.problem_tampered
    Problem.ANDROID_CANCELLED -> R.string.problem_android_cancelled
    Problem.ANDROID_BLOCKED -> R.string.problem_android_blocked
    Problem.ANDROID_CONFLICT -> R.string.problem_android_conflict
    Problem.ANDROID_DOWNGRADE -> R.string.problem_android_downgrade
    Problem.ANDROID_STORAGE -> R.string.problem_android_storage
    Problem.ANDROID_FAILED -> R.string.problem_android_failed
}

@Composable
fun problemText(p: Problem): String = stringResource(problemRes(p))
