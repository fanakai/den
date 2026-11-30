package ai.fanak.den.core.recipe

import ai.fanak.den.core.backend.KvCache
import ai.fanak.den.core.device.Accel
import ai.fanak.den.core.device.DeviceProfile
import ai.fanak.den.core.model.ModelFormat
import kotlin.math.abs
import kotlin.math.ln
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RecipeChoice(
    val backend: String,
    val accel: Accel,
    val format: ModelFormat,
    val quant: String,
    // Only where it was measured on that phone: F16 otherwise.
    @SerialName("kv_cache") val kvCache: KvCache = KvCache.F16,
)

@Serializable
data class Measurement(
    @SerialName("prefill_tps") val prefillTps: Double,
    @SerialName("decode_tps") val decodeTps: Double,
    val device: String,
    val date: String,
    @SerialName("peak_ram_mb") val peakRamMb: Int? = null,
    val protocol: String? = null,
    // SHA-256 of the measured file.
    val sha256: String? = null,
)

// The model a ranking was measured with: its GGUF architecture and its size in billions of parameters.
@Serializable
data class ModelSize(
    val arch: String,
    @SerialName("params_b") val paramsB: Double,
)

/**
 * One choice measured at two prompt lengths on that phone: prefill, then decode with that prompt in the context. The
 * router estimates the time of a request from them, for an app that says how long its prompts and answers are.
 */
@Serializable
data class PathSpeed(
    val choice: RecipeChoice,
    @SerialName("prompt_tokens") val promptTokens: Int,
    @SerialName("prefill_tps") val prefillTps: Double,
    @SerialName("decode_tps") val decodeTps: Double,
    @SerialName("long_prompt_tokens") val longPromptTokens: Int,
    @SerialName("prefill_long_tps") val prefillLongTps: Double,
    @SerialName("decode_long_tps") val decodeLongTps: Double,
) {
    /** Seconds for [prompt] tokens and an answer of [output] tokens; speeds between the two points, held beyond them. */
    fun seconds(prompt: Int, output: Int): Double {
        val span = longPromptTokens - promptTokens
        val t = if (span <= 0) 0.0 else ((prompt - promptTokens).toDouble() / span).coerceIn(0.0, 1.0)
        val prefill = prefillTps + t * (prefillLongTps - prefillTps)
        val decode = decodeTps + t * (decodeLongTps - decodeTps)
        return prompt / prefill + output / decode
    }
}

// The choices in order for one measured model; `measured` is for the first choice, `speeds` for any of them.
@Serializable
data class Ranking(
    val model: ModelSize,
    val choices: List<RecipeChoice>,
    val measured: Measurement? = null,
    val speeds: List<PathSpeed> = emptyList(),
)

// A choice that fails for one model (crash, unsupported operator, wrong output) although it suits its size.
@Serializable
data class Avoid(
    val model: ModelSize,
    val choice: RecipeChoice,
    val reason: String,
)

/**
 * What works best on one SoC (or a whole family, when `soc` is null), by model size: speed depends mostly on the
 * chip, the engine, the accelerator, the quant and the size, so a few measured sizes cover every model.
 */
@Serializable
data class Recipe(
    val schema: Int = 1,
    @SerialName("soc_family") val socFamily: String,
    val soc: String? = null,
    val rankings: List<Ranking>,
    val avoid: List<Avoid> = emptyList(),
) {
    /**
     * The ranking for a model of this architecture and size: the nearest measured size on a log scale, among the
     * rankings of the same architecture when there are any. Null without a size.
     */
    fun rankingFor(arch: String?, params: Long?, sameSize: Boolean = false): Ranking? {
        if (params == null || params <= 0) return null
        if (sameSize) return rankings.firstOrNull { it.model.arch == arch && near(it.model.paramsB, params) }
        val sameArch = rankings.filter { it.model.arch == arch }
        val pool = sameArch.ifEmpty { rankings }
        val b = params / 1e9
        return pool.minByOrNull { abs(ln(it.model.paramsB / b)) }
    }

    // The ranking's choices, without those to avoid for this model (same architecture, same measured size).
    // [sameSize]: only a ranking measured with this architecture and size, as for the first-run benchmark.
    fun choicesFor(arch: String?, params: Long?, sameSize: Boolean = false): List<RecipeChoice> {
        val r = rankingFor(arch, params, sameSize) ?: return emptyList()
        return r.choices - avoidsFor(arch, params).map { it.choice }.toSet()
    }

    /** The choices to avoid for a model of this architecture and size. */
    fun avoidsFor(arch: String?, params: Long?): List<Avoid> =
        if (params == null || params <= 0) emptyList() else avoid.filter { it.model.arch == arch && near(it.model.paramsB, params) }

    /** The measured speeds of the ranking [choicesFor] uses. */
    fun speedsFor(arch: String?, params: Long?, sameSize: Boolean = false): List<PathSpeed> =
        rankingFor(arch, params, sameSize)?.speeds.orEmpty()

    private fun near(paramsB: Double, params: Long) = abs(ln(paramsB / (params / 1e9))) < ln(1.25)

    companion object {
        const val SCHEMA = 1
    }
}

interface RecipeStore {
    // Exact SoC matches first, then family matches.
    fun find(device: DeviceProfile): List<Recipe>
}

class InMemoryRecipeStore(private val recipes: List<Recipe>) : RecipeStore {
    override fun find(device: DeviceProfile): List<Recipe> {
        val exact = recipes.filter { it.soc == device.soc }
        val family = recipes.filter { it.soc == null && it.socFamily == device.socFamily }
        return exact + family
    }
}
