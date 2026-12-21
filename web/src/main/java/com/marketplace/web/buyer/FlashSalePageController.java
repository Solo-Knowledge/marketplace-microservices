package com.marketplace.web.buyer;

import com.marketplace.web.api.ApiException;
import com.marketplace.web.api.MarketplaceApi;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * "Mua ngay" on a flash sale. A placed order opens its page; a refusal the buyer can understand
 * (sold out, not open, already used, too fast) goes back to the product with a message, shown by
 * the product page in the {@code alert} fragment. Any other error is left to {@code ApiErrorAdvice}.
 */
@Controller
class FlashSalePageController {

    /** The order service's ProblemDetail {@code code} on a 409, and what the buyer reads. */
    static final Map<String, String> REFUSALS = Map.of(
            "SOLD_OUT", "Đã hết suất. Suất có thể mở lại nếu người mua trước không thanh toán.",
            "SALE_NOT_OPEN", "Đợt sale chưa bắt đầu hoặc đã kết thúc.",
            "ALREADY_USED", "Bạn đã dùng lượt mua của đợt sale này.");

    private final MarketplaceApi api;

    FlashSalePageController(MarketplaceApi api) {
        this.api = api;
    }

    @PostMapping("/flash-sales/{saleId}/buy")
    String buyNow(@PathVariable UUID saleId, @RequestParam UUID productId, RedirectAttributes redirect) {
        try {
            return "redirect:/orders/" + api.buyNow(saleId).id() + "?placed=1";
        } catch (ApiException ex) {
            String message = refusal(ex);
            if (message == null) {
                throw ex;
            }
            redirect.addFlashAttribute("alert", message);
            return "redirect:/products/" + productId;
        }
    }

    private static @Nullable String refusal(ApiException ex) {
        if (ex.isRateLimited()) {
            return ApiException.TOO_FAST;
        }
        if (ex.status() == HttpStatus.CONFLICT.value() && ex.code() != null) {
            return REFUSALS.get(ex.code());
        }
        return null;
    }
}
