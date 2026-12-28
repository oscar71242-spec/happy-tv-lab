import unittest

from PIL import Image, ImageDraw

from focus_frame import AMBER, has_any_edge, has_frame

BOX = (112, 760, 374, 940)


def picture(draw=lambda d: None):
    image = Image.new("RGB", (1920, 1080), (10, 17, 28))
    d = ImageDraw.Draw(image)
    d.rounded_rectangle(BOX, 24, fill=(66, 54, 43))
    draw(d)
    return image


def frame(d):
    d.rounded_rectangle((107, 756, 379, 944), 25, outline=AMBER, width=4)


class FrameTest(unittest.TestCase):
    def test_real_frame(self):
        self.assertTrue(has_frame(picture(frame), BOX))

    def test_no_frame_but_same_color_inside(self):
        cases = {
            "沒有框": lambda d: None,
            "內部大片同色": lambda d: d.rectangle((140, 790, 346, 910), fill=AMBER),
            "整張卡片同色": lambda d: d.rounded_rectangle(BOX, 24, fill=AMBER),
            "內部較小的框": lambda d: d.rectangle((135, 783, 351, 917), outline=AMBER, width=4),
        }
        for name, draw in cases.items():
            with self.subTest(name):
                self.assertFalse(has_frame(picture(draw), BOX))
                self.assertFalse(has_any_edge(picture(draw), BOX))

    def test_broken_frame(self):
        def missing_side(d):
            frame(d)
            d.rectangle((370, 780, 390, 920), fill=(10, 17, 28))

        def gap(d):
            frame(d)
            d.rectangle((200, 750, 230, 765), fill=(66, 54, 43))

        for draw in (missing_side, gap):
            self.assertFalse(has_frame(picture(draw), BOX))

    def test_neighbour_is_not_counted(self):
        self.assertFalse(has_any_edge(picture(frame), (398, 760, 660, 940)))


if __name__ == "__main__":
    unittest.main(verbosity=2)
