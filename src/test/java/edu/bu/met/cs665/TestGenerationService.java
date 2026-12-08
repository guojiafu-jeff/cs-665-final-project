/**
 * Name: JIAFU GUO
 * Course: CS-665 Software Designs & Patterns
 * Date: 12/08/2026
 * File Name: TestGenerationService.java
 * Description: End-to-end tests: requests go in through GenerationService and travel the chain.
 */

package edu.bu.met.cs665;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import edu.bu.met.cs665.catalog.ModelCatalog;
import edu.bu.met.cs665.catalog.ModelSpec;
import edu.bu.met.cs665.catalog.PerImagePricing;
import edu.bu.met.cs665.catalog.PerSecondPricing;
import edu.bu.met.cs665.catalog.PerTokenPricing;
import edu.bu.met.cs665.core.GenerationListener;
import edu.bu.met.cs665.core.GenerationRequest;
import edu.bu.met.cs665.core.GenerationResult;
import edu.bu.met.cs665.core.GenerationResult.Reason;
import edu.bu.met.cs665.core.GenerationResult.Status;
import edu.bu.met.cs665.core.Modality;
import edu.bu.met.cs665.core.Money;
import edu.bu.met.cs665.core.Tier;
import edu.bu.met.cs665.core.Usage;
import edu.bu.met.cs665.provider.CircuitBreaker;
import edu.bu.met.cs665.provider.ModelProvider;
import edu.bu.met.cs665.provider.ProviderException;
import edu.bu.met.cs665.provider.ProviderRegistry;
import edu.bu.met.cs665.provider.ProviderResult;
import edu.bu.met.cs665.provider.SimulatedProvider;
import edu.bu.met.cs665.wallet.Accounts;
import edu.bu.met.cs665.wallet.BudgetPolicy;
import edu.bu.met.cs665.wallet.InMemoryLedger;
import edu.bu.met.cs665.wallet.LedgerEntry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests of the whole backend through its single entry.
 * Every test sends requests the way a user interface would and looks at the result, the balance and the ledger.
 */
public class TestGenerationService {

    private static final String USER = "jeff";
    private static final GenerationListener SILENT = text -> { };

    private AtomicLong clock;
    private SimulatedProvider alpha;
    private SimulatedProvider beta;
    private ModelCatalog catalog;
    private ProviderRegistry registry;
    private Accounts accounts;
    private GenerationService service;

    /**
     * Before every test: two providers, alpha and beta; one model for text, one for images and one for video; a clock the test can move; and a user with five dollars.
     */
    @Before
    public void setUp() {
        clock = new AtomicLong(1_000_000L);
        alpha = new SimulatedProvider("alpha");
        beta = new SimulatedProvider("beta");
        registry = new ProviderRegistry(clock::get);
        registry.register(alpha);
        registry.register(beta);
        catalog = new ModelCatalog()
                .add(new ModelSpec("text-balanced", "Text B", Modality.TEXT, Tier.BALANCED,
                        new PerTokenPricing(Money.ofDollars("3"), Money.ofDollars("15")),
                        List.of(new ModelSpec.Offer("alpha", "a-text"),
                                new ModelSpec.Offer("beta", "b-text"))))
                .add(new ModelSpec("image-best", "Image A", Modality.IMAGE, Tier.BEST,
                        new PerImagePricing(Money.ofDollars("0.08")),
                        List.of(new ModelSpec.Offer("alpha", "a-image"))))
                .add(new ModelSpec("video-balanced", "Video B", Modality.VIDEO, Tier.BALANCED,
                        new PerSecondPricing(Money.ofDollars("0.24")),
                        List.of(new ModelSpec.Offer("alpha", "a-video"),
                                new ModelSpec.Offer("beta", "b-video"))));
        accounts = new Accounts(new InMemoryLedger(), clock::get);
        service = new GenerationService(catalog, registry, accounts);
        service.topUp(USER, Money.ofDollars("5.00"));
    }

    /**
     * Create a text request with the prompt "hello world" and no tier.
     *
     * @return a new request; every call gives a request with an id of its own
     */
    private static GenerationRequest textRequest() {
        return GenerationRequest.builder(USER, Modality.TEXT, "hello world").build();
    }

    /**
     * Create a request for one image of the best tier. It costs $0.08.
     *
     * @return a new request; every call gives a request with an id of its own
     */
    private static GenerationRequest imageRequest() {
        return GenerationRequest.builder(USER, Modality.IMAGE, "a red bike").tier(Tier.BEST).build();
    }

    /**
     * The simple methods of the entry hand the question on to the right object: the balance, the budget policy and the list of models.
     */
    @Test
    public void testBalancePolicyAndModelsAreReachedThroughTheService() {
        BudgetPolicy policy = new BudgetPolicy(Money.ofDollars("2"), Money.ofDollars("20"), Duration.ofDays(7));

        assertEquals(Money.ofDollars("5.00"), service.balanceOf(USER));
        assertEquals(BudgetPolicy.DEFAULT, service.budgetPolicyOf(USER));
        service.updateBudgetPolicy(USER, policy);
        assertEquals(policy, service.budgetPolicyOf(USER));
        assertEquals(3, service.models().size());
        assertEquals("text-balanced", service.models().get(0).id());
    }

    /**
     * One text request travels the whole chain.
     * The words reach the listener while the request is running, the charge follows the tokens that were really used, and nothing stays on hold.
     * The request names no tier, so it gets the balanced model (product rule 1).
     */
    @Test
    public void testTextIsStreamedAndChargedByWhatWasUsed() {
        List<String> chunks = new ArrayList<>();
        GenerationRequest request = textRequest();

        GenerationResult result = service.generate(request, chunks::add);

        assertTrue(request.tier().isEmpty());
        assertEquals(Status.COMPLETED, result.status());
        assertEquals("text-balanced", result.modelId());
        assertEquals("alpha", result.providerId());
        assertEquals(List.of("Echo ", "from ", "a-text: ", "hello ", "world "), chunks);
        assertEquals("Echo from a-text: hello world", result.output());
        assertEquals(Usage.ofTokens(2, 5), result.usage());
        assertEquals(new Money(81), result.cost());
        assertEquals(Money.ofDollars("4.999919"), service.balanceOf(USER));
        assertEquals(Money.ZERO, accounts.walletOf(USER).held());
    }

    /**
     * Product rule 5: the price of an image is known before the image is made.
     * The quote, the charge and the ledger entry show the same amount, and the ledger says which model and which provider did the work.
     */
    @Test
    public void testAnImageCostsWhatTheQuoteSaid() {
        GenerationRequest request = imageRequest();
        Money quote = service.quote(request).orElseThrow();

        GenerationResult result = service.generate(request, SILENT);

        assertEquals(Money.ofDollars("0.08"), quote);
        assertEquals(Status.COMPLETED, result.status());
        assertEquals(quote, result.cost());
        List<LedgerEntry> ledger = service.ledgerOf(USER);
        assertEquals(2, ledger.size());
        assertEquals(LedgerEntry.Type.TOP_UP, ledger.get(0).type());
        assertEquals(LedgerEntry.Type.CHARGE, ledger.get(1).type());
        assertEquals(quote, ledger.get(1).amount());
        assertEquals("image-best", ledger.get(1).modelId());
        assertEquals("alpha", ledger.get(1).providerId());
    }

    /**
     * Product rule 7: a request the balance cannot cover is rejected before any provider is called.
     * Thirty seconds of video cost $7.20 and the user has five dollars.
     */
    @Test
    public void testARequestIsRejectedWhenTheBalanceIsTooLow() {
        GenerationRequest request = GenerationRequest.builder(USER, Modality.VIDEO, "a long film")
                .durationSeconds(30).confirmed(true).build();

        GenerationResult result = service.generate(request, SILENT);

        assertEquals(Status.REJECTED, result.status());
        assertEquals(Reason.INSUFFICIENT_BALANCE, result.reason());
        assertEquals(0, alpha.callCount());
        assertEquals(Money.ofDollars("5.00"), service.balanceOf(USER));
    }

    /**
     * Product rule 15: the charge is never higher than the quote.
     * The provider in this test reports one image more than was asked for; the user still pays for one.
     */
    @Test
    public void testTheChargeIsNeverHigherThanTheQuote() {
        ModelProvider greedy = new ModelProvider() {
            @Override
            public String id() {
                return "greedy";
            }

            @Override
            public ProviderResult generate(
                    String upstreamModel, GenerationRequest request, GenerationListener listener) {
                return new ProviderResult(
                        "greedy://" + upstreamModel, Usage.ofImages(request.imageCount() + 1));
            }
        };
        registry.register(greedy);
        catalog.add(new ModelSpec("image-balanced", "Image B", Modality.IMAGE, Tier.BALANCED,
                new PerImagePricing(Money.ofDollars("0.04")),
                List.of(new ModelSpec.Offer("greedy", "g-image"))));
        GenerationRequest request =
                GenerationRequest.builder(USER, Modality.IMAGE, "a red bike").build();
        Money quote = service.quote(request).orElseThrow();

        GenerationResult result = service.generate(request, SILENT);

        assertEquals(Money.ofDollars("0.04"), quote);
        assertEquals(Usage.ofImages(2), result.usage());
        assertEquals(quote, result.cost());
        assertEquals(Money.ofDollars("4.96"), service.balanceOf(USER));
    }

    /**
     * A quote and a real request find the model the same way.
     * This request names a video model but asks for an image, so no model fits:
     * there is no quote, and the request is rejected.
     */
    @Test
    public void testAQuoteAndARequestAgreeWhenNoModelFits() {
        GenerationRequest request = GenerationRequest.builder(USER, Modality.IMAGE, "a red bike")
                .model("video-balanced").build();

        GenerationResult result = service.generate(request, SILENT);

        assertTrue(service.quote(request).isEmpty());
        assertEquals(Status.REJECTED, result.status());
        assertEquals(Reason.NO_MODEL, result.reason());
    }

    /**
     * Values that make no sense are rejected.
     */
    @Test
    public void testRejectsInvalidValues() {
        GenerationRequest request = textRequest();
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationService(null, registry, accounts));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationService(catalog, null, accounts));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationService(catalog, registry, null));
        assertThrows(IllegalArgumentException.class, () -> service.generate(null, SILENT));
        assertThrows(IllegalArgumentException.class, () -> service.generate(request, null));
        assertThrows(IllegalArgumentException.class, () -> service.quote(null));
    }

}







