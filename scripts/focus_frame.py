"""從截圖判斷按鈕四邊是否真的畫出琥珀色框。"""
from PIL import Image

AMBER = (255, 198, 109)
BAND = 12  # 按鈕邊界內外各看 12px，含 1.04 倍放大
CORNER = 30  # 圓角不列入
SEGMENTS = 10


def is_amber(pixel) -> bool:
    return sum(abs(p - q) for p, q in zip(pixel[:3], AMBER)) < 36


def side_coverage(image: Image.Image, bounds) -> dict[str, float]:
    """四邊各分 10 段，回傳每邊最差那一段的覆蓋率（0 到 1）。

    每個位置都要有 2 到 10px 厚的線；整片同色的背景或內部圖示不算框。
    """
    x0, y0, x1, y1 = bounds
    px = image.load()

    def has_line(points) -> bool:
        run = longest = 0
        for x, y in points:
            inside = 0 <= x < image.width and 0 <= y < image.height
            run = run + 1 if inside and is_amber(px[x, y]) else 0
            longest = max(longest, run)
        return 2 <= longest <= 10

    def worst(start, end, across) -> float:
        hits = [has_line(across(i)) for i in range(start + CORNER, end - CORNER)]
        if len(hits) < SEGMENTS:
            return 0.0
        cuts = [len(hits) * i // SEGMENTS for i in range(SEGMENTS + 1)]
        return min(sum(hits[p:q]) / (q - p) for p, q in zip(cuts, cuts[1:]))

    def band(edge):
        return range(edge - BAND, edge + BAND + 1)

    return {
        "上": worst(x0, x1, lambda x: [(x, y) for y in band(y0)]),
        "下": worst(x0, x1, lambda x: [(x, y) for y in band(y1)]),
        "左": worst(y0, y1, lambda y: [(x, y) for x in band(x0)]),
        "右": worst(y0, y1, lambda y: [(x, y) for x in band(x1)]),
    }


def has_frame(image, bounds) -> bool:
    return min(side_coverage(image, bounds).values()) >= 0.9


def has_any_edge(image, bounds) -> bool:
    return max(side_coverage(image, bounds).values()) >= 0.5
