"""图片占位题识别回归：DOM 只抓到 [图片] 文字时也必须走视觉通道而不是文本模型。"""
import unittest

from superstar.ai import Question


class ImagePlaceholderTest(unittest.TestCase):
    def test_image_placeholder_in_stem_or_options_marks_has_image(self):
        q1 = Question(qid="1", qtype="single", stem="[图片] 图中的是什么植物?", options=[("A", "蕨类"), ("B", "苔藓")])
        self.assertTrue(q1.has_image)
        q2 = Question(qid="2", qtype="single", stem="下列说法正确的是", options=[("A", "[图片]"), ("B", "以上都不是")])
        self.assertTrue(q2.has_image)
        q3 = Question(qid="3", qtype="single", stem="纯文字题目", options=[("A", "是"), ("B", "否")])
        self.assertFalse(q3.has_image)


if __name__ == "__main__":
    unittest.main()
