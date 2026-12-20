package com.matching.server.simulation;

import com.matching.server.simulation.DemoPersonaCatalog.DemoPersonaSpec;

import java.util.List;
import java.util.Locale;

/**
 * Sinh lời chào và phản hồi tiếng Việt tự nhiên theo ngữ cảnh, sở thích chung
 * và cụm tính cách của persona mô phỏng (không chứa nội dung nhạy cảm hay log).
 */
public final class DemoReplyGenerator {

    private DemoReplyGenerator() {}

    public static String buildOpeningGreeting(
            DemoPersonaSpec persona,
            String partnerDisplayName,
            List<String> sharedInterestsVi,
            boolean liveConnectMode
    ) {
        String name = (partnerDisplayName != null && !partnerDisplayName.isBlank())
                ? partnerDisplayName.trim()
                : "bạn";

        String sharedTopic = (sharedInterestsVi != null && !sharedInterestsVi.isEmpty())
                ? sharedInterestsVi.get(0)
                : null;

        if (liveConnectMode) {
            if (sharedTopic != null) {
                return "Chào " + name + "! Vừa khớp Live Connect luôn nè — thấy tụi mình cùng thích "
                        + sharedTopic + ", dạo này bạn có hay trải nghiệm món này không?";
            }
            return "Chào " + name + "! Rất vui được ghép nối trực tiếp với bạn. Hôm nay ngày của bạn thế nào?";
        }

        if (sharedTopic != null) {
            return "Chào " + name + " 👋 Tụi mình vừa match nè! Thấy bạn cũng thích " + sharedTopic
                    + ", mình có thể trò chuyện thêm về chủ đề này được không?";
        }
        return switch (persona.archetype()) {
            case DemoPersonaCatalog.ARCH_TECH_COFFEE ->
                    "Chào " + name + "! Mình vừa thấy tụi mình match nè, hôm nay bạn làm việc có bận lắm không?";
            case DemoPersonaCatalog.ARCH_ARTS_INDIE ->
                    "Chào " + name + " ✨ Vừa match với bạn xong, dạo này bạn đang nghe playlist hay xem phim gì hay không?";
            case DemoPersonaCatalog.ARCH_SPORTS_OUTDOOR ->
                    "Chào " + name + "! Rất vui được match với bạn, cuối tuần này bạn có dự định đi đâu hay vận động gì chưa?";
            case DemoPersonaCatalog.ARCH_COZY_INTROVERT ->
                    "Chào " + name + " ☕ Mình rất vui khi được kết nối với bạn, hy vọng tụi mình sẽ nói chuyện hợp nhau nha.";
            default ->
                    "Chào " + name + "! Vừa match xong là nhắn liền nè, rất vui được làm quen với bạn!";
        };
    }

    public static String buildContextualReply(
            DemoPersonaSpec persona,
            List<String> sharedInterestsVi,
            String incomingText,
            int turnIndex
    ) {
        String text = incomingText == null ? "" : incomingText.toLowerCase(Locale.ROOT).trim();
        String firstShared = (sharedInterestsVi != null && !sharedInterestsVi.isEmpty())
                ? sharedInterestsVi.get(0)
                : null;

        if (containsAny(text, "ngủ ngon", "tạm biệt", "bye", "hẹn gặp lại", "gặp sau")) {
            return "Chúc bạn nghỉ ngơi thật thoải mái nha! Có dịp rảnh tụi mình nhắn tiếp nhé 😊";
        }
        if (containsAny(text, "cà phê", "cafe", "coffee", "trà", "uống", "hẹn", "đi chơi")) {
            return switch (persona.archetype()) {
                case DemoPersonaCatalog.ARCH_COZY_INTROVERT ->
                        "Nghe hợp lý quá! Mình thích mấy quán cà phê nhỏ yên tĩnh để nói chuyện cho thoải mái, khi nào tiện tụi mình sắp xếp nha.";
                case DemoPersonaCatalog.ARCH_TECH_COFFEE ->
                        "Quá chuẩn gu mình luôn ☕ Mình hay ngồi mấy quán có ánh sáng dịu và đồ uống ổn, cuối tuần này bạn có rảnh không?";
                default ->
                        "Mình rất sẵn lòng! Tụi mình cứ tìm hiểu thêm chút rồi chọn một buổi cuối tuần đi cà phê cho vui nha.";
            };
        }
        if (containsAny(text, "cuối tuần", "rảnh", "làm gì", "sở thích", "thích gì")) {
            return switch (persona.archetype()) {
                case DemoPersonaCatalog.ARCH_TECH_COFFEE ->
                        "Cuối tuần mình hay đi cà phê sáng, nghịch vài dự án nhỏ hoặc tụ họp chơi board game cùng bạn bè. Còn bạn thì sao?";
                case DemoPersonaCatalog.ARCH_ARTS_INDIE ->
                        "Mình hay bật nhạc Indie, vác máy đi chụp vài góc phố hoặc ghé xem triển lãm mới. Bạn cũng thích mấy hoạt động chill vậy à?";
                case DemoPersonaCatalog.ARCH_SPORTS_OUTDOOR ->
                        "Cuối tuần mình thường dậy sớm chạy bộ hoặc hẹn bạn đánh cầu lông cho khỏe người. Bạn có hay chơi môn thể thao nào không?";
                case DemoPersonaCatalog.ARCH_COZY_INTROVERT ->
                        "Mình thích ở nhà đọc sách, tự nấu một bữa thật ngon và chơi cùng mèo thôi à. Nghe bình yên đúng không?";
                default ->
                        "Mình hay đi ăn thử quán mới hoặc tham gia câu lạc bộ giao lưu cuối tuần. Bạn thích kiểu đi dạo đông vui hay yên tĩnh?";
            };
        }
        if (containsAny(text, "nhạc", "phim", "sách", "guitar", "ảnh", "code", "lập trình", "game", "mèo", "chạy", "cầu lông", "du lịch", "nấu ăn")) {
            if (firstShared != null) {
                return "Nghe bạn nhắc tới là thấy đúng điểm chung " + firstShared
                        + " của tụi mình rồi! Dạo gần đây bạn có trải nghiệm gì mới đáng nhớ ở mảng đó không?";
            }
            return "Chủ đề đó thú vị đó! Kể mình nghe thêm về trải nghiệm gần nhất của bạn đi.";
        }
        if (containsAny(text, "xin chào", "chào", "hello", "hey", "làm quen", "alo")
                || text.equals("hi") || text.startsWith("hi ") || text.startsWith("hi!") || text.startsWith("hi,")) {
            return firstShared != null
                    ? "Chào bạn nha! Thấy tụi mình cùng gu " + firstShared + " nên bắt sóng khá nhanh luôn, bạn đang làm gì thế?"
                    : "Chào bạn nha! Rất vui được nói chuyện với bạn, hôm nay tâm trạng của bạn thế nào?";
        }
        if (text.contains("?")) {
            return switch (turnIndex % 3) {
                case 0 -> "Câu hỏi hay đó! Mình nghĩ điều quan trọng nhất khi tìm hiểu là cảm giác thoải mái và chân thành từ cả hai phía, còn góc nhìn của bạn thì sao?";
                case 1 -> firstShared != null
                        ? "Theo trải nghiệm của mình thì khá hợp gu nhau đó, nhất là khoản " + firstShared + ". Còn bạn thì thường ưu tiên điều gì nhất?"
                        : "Mình khá cởi mở với chuyện đó miễn là cả hai cùng tôn trọng nhịp sống của nhau. Bạn thấy sao?";
                default -> "Thú thật là mình rất thích cách bạn đặt câu hỏi thẳng thắn như vậy! Bạn có hay chia sẻ góc nhìn này với bạn bè không?";
            };
        }

        return switch (turnIndex % 4) {
            case 0 -> firstShared != null
                    ? "Nghe hợp ý ghê! Ngoài " + firstShared + " ra thì bình thường sau giờ làm/học bạn hay giải trí bằng gì?"
                    : "Nghe bạn chia sẻ thấy khá đồng điệu luôn á. Bình thường buổi tối bạn hay thư giãn bằng cách nào?";
            case 1 -> "Mình cũng hay nghĩ giống bạn ở điểm đó! Nói chuyện với bạn thấy tự nhiên hẳn luôn.";
            case 2 -> "Thú vị thật đó, có dịp gặp trực tiếp chắc còn nhiều chuyện để kể hơn nữa 😄";
            default -> "Cảm ơn bạn đã chia sẻ nha! Nếu có thời gian tụi mình giữ nhịp trò chuyện này tiếp nhé.";
        };
    }

    private static boolean containsAny(String haystack, String... needles) {
        if (haystack == null || haystack.isEmpty()) return false;
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
