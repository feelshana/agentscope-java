const PREVIEW_BYTES = 64 * 1024;

export interface TextSample {
  text: string;
  clipped: boolean;
}

/** Text previews never buffer a full remote attachment. A split final character is omitted. */
export async function readTextSample(response: Response): Promise<TextSample> {
  if (!response.body) throw new Error('附件没有可预览的内容');
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let remaining = PREVIEW_BYTES;
  let text = '';
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) return { text: text + decoder.decode(), clipped: false };
      text += decoder.decode(value.subarray(0, remaining), { stream: true });
      remaining -= value.length;
      if (remaining < 0) return { text, clipped: true };
    }
  } finally {
    void reader.cancel().catch(() => {});
  }
}
