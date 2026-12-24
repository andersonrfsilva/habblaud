package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.sessionModelGroups
import br.com.xlinx.habblaud.data.joinRole
import br.com.xlinx.habblaud.data.latestModelVersions
import br.com.xlinx.habblaud.data.modelBrand
import br.com.xlinx.habblaud.data.modelControlFields
import br.com.xlinx.habblaud.data.modelLabel
import br.com.xlinx.habblaud.data.ModelPrice
import br.com.xlinx.habblaud.data.modelOptionLabel
import br.com.xlinx.habblaud.data.modelPriceSuffix
import br.com.xlinx.habblaud.data.modelsByPrice
import br.com.xlinx.habblaud.data.parseModelPrices
import br.com.xlinx.habblaud.data.parseModelIntelligence
import br.com.xlinx.habblaud.data.parseModelCatalog
import br.com.xlinx.habblaud.data.modelPickerGroups
import br.com.xlinx.habblaud.data.modelPickerLabel
import br.com.xlinx.habblaud.data.providerLabel
import br.com.xlinx.habblaud.data.roleModelGroups
import br.com.xlinx.habblaud.data.snapshotModels
import br.com.xlinx.habblaud.data.splitRole
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.*

class RolesTest {
    @Test fun catalogReadsVersionAndOptionalMetadata() {
        val catalog = parseModelCatalog("""{"version":"v1","models":["openai/gpt"],"modelPrices":{"openai/gpt":{"input":1,"output":2}},"modelIntelligence":{"openai/gpt":42}}""")
        assertEquals("v1", catalog.version)
        assertEquals(listOf("openai/gpt"), catalog.models)
        assertEquals(ModelPrice(1.0, 2.0), catalog.prices["openai/gpt"])
        assertEquals(42, catalog.intelligence["openai/gpt"])
        assertTrue(catalog.nonZdrModels.isEmpty())
        assertTrue(parseModelCatalog("""{"version":"v2","models":[]}""").prices.isEmpty())
    }

    @Test fun nonZdrMarkerUsesExactIdsInBothOrdersWithoutChangingTheControlValue() {
        val id = "commandcode/vendor/gpt-5"
        val other = "commandcode/other/gpt-5"
        val catalog = parseModelCatalog("""{"version":"v1","models":["$id","$other"],"nonZdrModels":["$id",null,1]}""")
        assertEquals(setOf(id), catalog.nonZdrModels)
        val model = catalog.models.first()
        for (byPrice in listOf(false, true)) {
            assertEquals("GPT-5 · não-ZDR", modelPickerLabel(model, byPrice, true, catalog.nonZdrModels, "não-ZDR"))
            assertEquals("GPT-5", modelPickerLabel(other, byPrice, true, catalog.nonZdrModels, "não-ZDR"))
        }
        assertEquals("OpenAI · GPT-5", modelPickerLabel("openai/gpt-5", true, false, emptySet(), "não-ZDR"))
        assertEquals("""{"model":"$id"}""", buildJsonObject { modelControlFields(model, null) }.toString())
    }

    @Test fun modelShortcutsKeepSlotOrderAndSendOnlyExplicitThinking() {
        val model = "anthropic/claude-sonnet"
        val unavailable = "openai/gpt-5"
        val slots = listOf(null, "$model:high", model, "$model:low", unavailable)
        val models = listOf(model, "openrouter/claude-sonnet")
        fun choices(canControl: Boolean = true, pending: Boolean = false, advertised: List<String> = models) =
            modelShortcutChoices(slots, canControl, "claude-sonnet", "high", advertised, pending)

        val visible = choices()
        assertEquals(listOf(
            ModelShortcutChoice(model, "high", selected = true, enabled = true),
            ModelShortcutChoice(model, null, selected = true, enabled = true),
            ModelShortcutChoice(model, "low", selected = false, enabled = true),
            ModelShortcutChoice(unavailable, null, selected = false, enabled = false),
        ), visible)
        assertTrue(choices(canControl = false).isEmpty())
        assertTrue(choices(pending = true).none { it.enabled })
        assertTrue(choices(advertised = emptyList()).all { it.enabled })

        fun fields(choice: ModelShortcutChoice) =
            buildJsonObject { modelControlFields(choice.model, choice.thinking) }.toString()
        assertEquals("""{"model":"$model","thinking":"low"}""", fields(visible[2]))
        assertEquals("""{"model":"$model"}""", fields(visible[1]))
    }

    @Test fun modelNamesAreReadableWithoutLosingVersionsDatesOrVariants() {
        val examples = listOf(
            "openrouter/anthropic/claude-opus-5.5" to "Claude Opus 5.5",
            "anthropic/claude-sonnet-4-5-20250929" to "Claude Sonnet 4.5 · 20250929",
            "claude-3-5-sonnet-20241022" to "Claude Sonnet 3.5 · 20241022",
            "openai-codex/gpt-6.1-sol" to "GPT-6.1 Sol",
            "openrouter/google/gemini-3.8-flash" to "Gemini 3.8 Flash",
            "openrouter/deepseek/deepseek-v4-flash:free" to "DeepSeek V4 Flash · Free",
            "openrouter/meta-llama/llama-3.3-70b-instruct" to "Llama 3.3 70B Instruct",
            "openrouter/z-ai/glm-4.6" to "GLM 4.6",
            "openrouter/minimax/minimax-m2.5" to "MiniMax M2.5",
            "openrouter/qwen/qwen3-vl-235b-a22b-instruct" to "Qwen3 VL 235B A22b Instruct",
            "vendor/custom_model-v2:exact" to "Custom Model V2 · Exact",
            "vendor/custom_model-v2-20260101:thinking" to "Custom Model V2 · 20260101 · Thinking",
        )
        examples.forEach { (raw, label) ->
            assertEquals(label, modelOptionLabel(raw), raw)
            assertEquals(label, modelLabel(raw.substringAfterLast('/')), raw)
        }
        assertEquals("Anthropic · Claude Sonnet 4.5 · 20250929", modelLabel("anthropic/claude-sonnet-4-5-20250929"))
    }

    @Test fun normalizedSearchKeepsExactModelIdsAndRawVersionOrder() {
        val models = listOf(
            "anthropic/claude-opus-4-20250514",
            "anthropic/claude-opus-4-8",
            "anthropic/claude-opus-5-5",
            "anthropic/claude-opus-5",
        )
        val expected = listOf(models[2], models[3], models[1], models[0])
        assertEquals(listOf("anthropic" to expected), roleModelGroups(models, query = "Claude Opus"))
        assertEquals(listOf(models[2]), roleModelGroups(models, query = "Opus 5.5").single().second)
        assertEquals(listOf(models[0]), roleModelGroups(models, query = "20250514").single().second)
        assertEquals(listOf(models[1]), roleModelGroups(models, query = "claude-opus-4-8").single().second)
        val variant = "local/custom_model-v2:exact"
        assertEquals(listOf("local" to listOf(variant)), roleModelGroups(models + variant, query = "Custom Model Exact"))
    }

    @Test fun modelBrandByFamilyOnlyForKnownNames() {
        assertEquals("claude", modelBrand("claude-opus-5-5"))
        assertEquals("claude", modelBrand("anthropic/claude-sonnet-5-5"))
        assertEquals("openai", modelBrand("gpt-5.5"))
        assertEquals("openai", modelBrand("o3-mini"))
        assertEquals("openai", modelBrand("codex-mini-latest"))
        assertEquals("gemini", modelBrand("gemini-3-pro"))
        assertNull(modelBrand("ollama-o1x"))
        assertNull(modelBrand("llama3"))
        assertNull(modelBrand(null))
    }

    @Test fun thinkingSuffixOnlyWhenItIsAKnownLevel() {
        assertEquals("openai-codex/gpt-6-luna" to "high", splitRole("openai-codex/gpt-6-luna:high"))
        assertEquals("ollama/llama3:8b" to null, splitRole("ollama/llama3:8b"))
        assertEquals("ollama/llama3:8b" to "low", splitRole("ollama/llama3:8b:low"))
        assertEquals("typesafe/jev-latest" to null, splitRole("typesafe/jev-latest"))
        assertEquals("a/b:max", joinRole("a/b", "max"))
        assertEquals("a/b", joinRole("a/b", null))
    }

    @Test fun modelsAnnouncedByOpenAgentsWithoutRepeats() {
        val snapshot = """{"agents":[{"models":["b/y","a/x"]},{"models":["a/x",3]},{}]}"""
        assertEquals(listOf("a/x", "b/y"), snapshotModels(snapshot))
    }

    @Test fun commandCodeProviderLabelUsesProductName() {
        assertEquals("Command Code", providerLabel("commandcode"))
    }

    @Test fun pickerGroupsByProviderAndOpenRouterVendorNewestFirstWithoutNoisyVariantsOrDatedCopies() {
        val models = listOf(
            "openrouter/~anthropic/claude-opus-latest", "openrouter/google/gemini-2.5-flash:batch", "openrouter/google/gemini-2.5-flash:free",
            "anthropic/claude-opus-4-8", "openrouter/google/gemini-2.5-flash", "openrouter/deepseek/deepseek-v4-pro",
            "anthropic/claude-haiku-4-5-20251001", "anthropic/claude-opus-5", "anthropic/claude-haiku-4-5", "anthropic/claude-opus-5-5",
            "anthropic/claude-opus-4-20250514", "google-antigravity/gemini-3.8-flash", "google-antigravity/gemini-3.5-flash-lite",
            "google-antigravity/gemini-3.5-flash",
        )
        assertEquals(listOf(
            "anthropic" to listOf("anthropic/claude-haiku-4-5", "anthropic/claude-opus-5-5", "anthropic/claude-opus-5", "anthropic/claude-opus-4-8", "anthropic/claude-opus-4-20250514"),
            "google-antigravity" to listOf("google-antigravity/gemini-3.8-flash", "google-antigravity/gemini-3.5-flash", "google-antigravity/gemini-3.5-flash-lite"),
            "openrouter/deepseek" to listOf("openrouter/deepseek/deepseek-v4-pro"),
            "openrouter/google" to listOf("openrouter/google/gemini-2.5-flash"),
        ), roleModelGroups(models))
        assertEquals("OpenRouter · DeepSeek", providerLabel("openrouter/deepseek"))
        assertEquals("DeepSeek V4 Pro", modelOptionLabel("openrouter/deepseek/deepseek-v4-pro"))
        assertEquals("OpenRouter · DeepSeek · DeepSeek V4 Pro", modelLabel("openrouter/deepseek/deepseek-v4-pro"))
        // Filtro por busca mantém o modelo atual.
        assertEquals(listOf(
            "anthropic" to listOf("anthropic/claude-opus-5-5"),
            "openrouter/deepseek" to listOf("openrouter/deepseek/deepseek-v4-pro"),
        ), roleModelGroups(models, keep = "anthropic/claude-opus-5-5", query = "deepseek"))
        // O modelo atual do papel nunca some, mesmo sendo uma variante escondida.
        assertEquals(listOf("anthropic/claude-haiku-4-5", "anthropic/claude-haiku-4-5-20251001"), roleModelGroups(listOf("anthropic/claude-haiku-4-5"), keep = "anthropic/claude-haiku-4-5-20251001").single().second)
    }

    @Test fun searchMatchesModelProviderAndManufacturerWithAllTermsIgnoringCase() {
        val model = "openrouter/mistralai/mistral-large"
        val models = listOf(model, "anthropic/claude-opus-5", "openai/gpt-5")
        listOf("mistral-large", "OPENROUTER", "Mistral", "  openrouter \t MISTRAL\nlarge  ").forEach { query ->
            assertEquals(listOf("openrouter/mistralai" to listOf(model)), roleModelGroups(models, query = query))
        }
        assertTrue(roleModelGroups(models, query = "openrouter claude").isEmpty())
        assertTrue(roleModelGroups(models, query = "missing-model").isEmpty())
        assertEquals(roleModelGroups(models), roleModelGroups(models, query = " \t\n"))
    }

    @Test fun newNoisySuffixesOnlyHideOpenRouterVariantsAndNeverRewriteIds() {
        val visible = listOf(
            "local/model:free", "local/model:extended",
            "openrouter/vendor/model", "openrouter/vendor/model:thinking", "openrouter/vendor/model:exact",
            "openrouter/other/model", "openrouter/vendor/only-dated-20260101",
        )
        val hidden = listOf(
            "local/model:batch",
            "openrouter/vendor/model:free", "openrouter/vendor/model:batch", "openrouter/vendor/model:extended",
            "openrouter/~vendor/model", "openrouter/vendor/model-20260101",
        )
        assertEquals(visible.toSet(), roleModelGroups(visible + hidden + visible).flatMap { it.second }.toSet())
        hidden.forEach { current ->
            val groups = roleModelGroups(visible + hidden, keep = current, query = "no-match")
            assertEquals(listOf(current), groups.flatMap { it.second })
        }
        assertEquals("Model", modelOptionLabel("openrouter/~vendor/model"))
        assertEquals("OpenRouter · vendor · Model", modelLabel("openrouter/~vendor/model"))
    }

    @Test fun currentModelStaysEvenWhenAbsentFromCatalogAndQueryChanges() {
        val current = "openrouter/~vendor/current:free"
        val models = listOf("openrouter/vendor/model")
        listOf("", "m", "model", "no-match", "").forEach { query ->
            val shown = roleModelGroups(models, keep = current, query = query).flatMap { it.second }
            assertTrue(current in shown)
            assertEquals(shown.size, shown.toSet().size)
        }
        assertEquals(listOf(current), roleModelGroups(emptyList(), keep = current, query = "no-match").single().second)
    }

    @Test fun modelPickerShowsTheNewestVersionOfEachFamily() {
        val models = listOf(
            "anthropic/claude-opus-4-5",
            "anthropic/claude-opus-4-1",
            "anthropic/claude-opus-4-20250514",
            "anthropic/claude-sonnet-4-5",
            "anthropic/claude-3-5-sonnet-20241022",
            "anthropic/claude-sonnet-4-5:thinking",
            "openai/gpt-5.1",
            "openai/gpt-5",
            "openai/gpt-5-mini",
            "openai/gpt-4.1-mini",
            "google/gemini-2.5-pro",
            "google/gemini-3-pro",
        )
        val (latest, older) = latestModelVersions(models, keep = null)
        assertEquals(listOf(
            "anthropic/claude-opus-4-5",
            "anthropic/claude-sonnet-4-5",
            "anthropic/claude-sonnet-4-5:thinking",
            "openai/gpt-5.1",
            "openai/gpt-5-mini",
            "google/gemini-3-pro",
        ), latest)
        assertEquals(listOf(
            "anthropic/claude-opus-4-1",
            "anthropic/claude-opus-4-20250514",
            "anthropic/claude-3-5-sonnet-20241022",
            "openai/gpt-5",
            "openai/gpt-4.1-mini",
            "google/gemini-2.5-pro",
        ), older)

        val (withCurrent, _) = latestModelVersions(models, keep = "openai/gpt-5")
        assertContains(withCurrent, "openai/gpt-5")
        assertContains(withCurrent, "openai/gpt-5.1")
    }

    @Test fun equalVersionsKeepFirstAndIgnoreSnapshotNumbersBeforeVariants() {
        val models = listOf(
            "anthropic/claude-opus-4:thinking",
            "anthropic/claude-opus-4-20250514:thinking",
            "anthropic/claude-opus-4-20260514",
            "anthropic/claude-opus-4.0",
        )
        assertEquals(listOf(models[0], models[3]) to listOf(models[1], models[2]), latestModelVersions(models, keep = null))
    }

    @Test fun modelPickerCollapsesEachProviderSeparatelyAndSearchShowsOlderMatches() {
        val models = listOf(
            "openai/gpt-5.2", "openai/gpt-5.1", "openai/gpt-5",
            "openrouter/openai/gpt-5.1", "openrouter/openai/gpt-5",
        )
        val (direct, router) = modelPickerGroups(models, keep = models[1], query = "")
        assertEquals("openai", direct.provider)
        assertEquals(models.take(2), direct.latest)
        assertEquals(listOf(models[2]), direct.older)
        assertEquals("openrouter/openai", router.provider)
        assertEquals(listOf(models[3]), router.latest)
        assertEquals(listOf(models[4]), router.older)

        val (filteredDirect, filteredRouter) = modelPickerGroups(models, keep = models[1], query = "gpt-5")
        assertEquals(models.take(3), filteredDirect.latest)
        assertEquals(models.drop(3), filteredRouter.latest)
        assertTrue(filteredDirect.older.isEmpty())
        assertTrue(filteredRouter.older.isEmpty())
    }

    @Test fun numericVersionsAndAlphanumericSuffixesHaveConsistentOrder() {
        val expected = listOf("openrouter/vendor/model-2", "openrouter/vendor/model-1", "openrouter/vendor/model-1b")
        expected.indices.forEach { offset ->
            val input = expected.drop(offset) + expected.take(offset)
            listOf(input, input.reversed()).forEach { models ->
                assertEquals(expected, roleModelGroups(models).single().second)
            }
        }
    }

    @Test
    fun modelPriceSuffixFormatsUsdPerMillion() {
        assertEquals(" · $0.15 / $0.6", modelPriceSuffix(ModelPrice(0.15, 0.6), "grátis"))
        assertEquals(" · $2 / $10", modelPriceSuffix(ModelPrice(2.0, 10.0), "grátis"))
        assertEquals(" · $0.038 / $1.235", modelPriceSuffix(ModelPrice(0.0376, 1.23456), "grátis"))
        assertEquals(" · grátis", modelPriceSuffix(ModelPrice(0.0, 0.0), "grátis"))
        assertEquals("", modelPriceSuffix(null, "grátis"))
    }

    @Test
    fun parseModelPricesKeepsOnlyValidEntries() {
        val raw = kotlinx.serialization.json.Json.parseToJsonElement("""{"a/b":{"input":3,"output":15},"c":{"input":-1,"output":1},"d":{"input":"1","output":1},"e":5}""")
        assertEquals(mapOf("a/b" to ModelPrice(3.0, 15.0)), parseModelPrices(raw))
        assertEquals(emptyMap(), parseModelPrices(null))
    }

    @Test
    fun modelPriceSuffixAppendsIntelligenceIndex() {
        assertEquals(" · $2 / $10 · IA 55", modelPriceSuffix(ModelPrice(2.0, 10.0), "grátis", 55))
        assertEquals(" · IA 55", modelPriceSuffix(null, "grátis", 55))
        assertEquals(" · $2 / $10", modelPriceSuffix(ModelPrice(2.0, 10.0), "grátis", null))
    }

    @Test
    fun parseModelIntelligenceKeepsOnlyValidEntries() {
        val raw = kotlinx.serialization.json.Json.parseToJsonElement("""{"a/b":55.4,"c":-1,"d":101,"e":"50","f":{"x":1},"g":0,"h":99.6}""")
        assertEquals(mapOf("a/b" to 55, "g" to 0, "h" to 100), parseModelIntelligence(raw))
        assertEquals(emptyMap(), parseModelIntelligence(null))
    }

    @Test fun modelsByPriceSortsByInputOutputIdFreeFirstUnpricedLastAndKeepsCurrent() {
        val prices = mapOf(
            "a/caro" to ModelPrice(3.0, 15.0), "a/barato" to ModelPrice(0.1, 0.4), "b/barato-saida" to ModelPrice(0.1, 0.2),
            "c/z" to ModelPrice(1.0, 1.0), "c/y" to ModelPrice(1.0, 1.0), "x/gratis" to ModelPrice(0.0, 0.0),
            "e/saida-cara" to ModelPrice(0.05, 2.0),
        )
        val models = listOf("s/sem2", "a/caro", "c/z", "s/sem1", "a/barato", "e/saida-cara", "x/gratis", "b/barato-saida", "c/y")
        assertEquals(listOf("x/gratis", "b/barato-saida", "a/barato", "c/y", "c/z", "e/saida-cara", "a/caro", "s/sem2", "s/sem1"), modelsByPrice(models, prices))
        assertEquals(listOf("a/barato", "a/caro"), modelsByPrice(listOf("a/caro"), prices, keep = "a/barato"))
        assertEquals(listOf("a/caro", "q/atual"), modelsByPrice(listOf("a/caro"), prices, keep = "q/atual"))
        assertEquals(listOf("a/caro", "q/atual"), modelsByPrice(listOf("a/caro", "q/atual"), prices, keep = "q/atual"))
    }

    @Test fun sessionPickerAcceptsBareIdsByFamilyNewestFirst() {
        val models = listOf("claude-sonnet-4-6", "claude-sonnet-5-6", "gpt-6.2-sol", "gpt-6.1-sol", "moonshotai/kimi-k3")
        assertEquals(listOf("claude", "gpt", "moonshotai"), sessionModelGroups(models, null, "", false).map { it.provider })
        val merged = sessionModelGroups(models, null, "", true).single()
        assertEquals(listOf("claude-sonnet-5-6", "gpt-6.2-sol", "moonshotai/kimi-k3"), merged.latest)
        assertEquals(listOf("claude-sonnet-4-6", "gpt-6.1-sol"), merged.older)
        assertEquals(listOf("gpt-6.2-sol", "gpt-6.1-sol"), sessionModelGroups(models, null, "gpt", true).single().latest)
        assertTrue("claude-sonnet-4-6" in sessionModelGroups(models, "claude-sonnet-4-6", "", true).single().latest)
        // Papéis do omp continuam exigindo provedor/modelo.
        assertEquals(listOf("moonshotai"), roleModelGroups(models).map { it.first })
    }
}
