package com.zipinfo.data.raw;

import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.PyText;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * 국토부 스냅샷 zip을 풀지 않고 읽는다(파이썬 picker snapshot.Snapshot의 read_page·items와 같게, 설계 b판 2.3 6·7).
 * <ul>
 * <li>zip 안 꼴: {@code <top>/raw/<api>/<코드>/<YYYYMM>_p<쪽>.xml.gz}. 맨 위 폴더가 하나가 아니면 멈춘다.</li>
 * <li>이름은 UTF-8 표시가 없으면 cp437로 읽는다(파이썬 zipfile). 정규식의 숫자는 유니코드 숫자다(파이썬 \d).</li>
 * <li>같은 쪽 번호가 둘이면 zip 차례로 뒤의 것을 쓴다(파이썬 dict). 쪽은 번호 차례로 읽는다.</li>
 * <li>XML은 ElementTree와 같게 읽는다: 요소의 글은 첫 자식 요소 앞의 글(주석은 건너뛰고 잇는다), 같은 이름의 칸은 뒤의 것,
 *     이름공간이 있으면 {@code {uri}이름}. 맨 위가 response가 아니거나 resultCode가 00·000이 아니거나 totalCount가 숫자가 아니면 멈춘다.</li>
 * <li>자바가 더 엄격한 곳: DOCTYPE이 든 쪽, 인코딩 선언이 UTF-8이 아닌 쪽, UTF-16 쪽은 멈춘다.</li>
 * </ul>
 */
public final class SnapshotZip implements RawBundles, Closeable {
    /** zip 안 쪽 이름(맨 위 폴더 뒤). 파이썬 snapshot._PAGE와 같다. */
    public static final Pattern PAGE = Pattern.compile("raw/([a-z_]+)/(\\d{5})/(\\d{6})_p(\\d+)\\.xml\\.gz",
            Pattern.UNICODE_CHARACTER_CLASS);
    /** zip 안 완료 표시 이름. 파이썬 snapshot._DONE과 같다(3단계 원문 확인이 쓴다). */
    public static final Pattern DONE = Pattern.compile("raw/([a-z_]+)/(\\d{5})/(\\d{6})\\.done",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern ENCODING = Pattern.compile("encoding\\s*=\\s*[\"']([^\"']*)[\"']");

    private final ZipFile zf;
    private final Map<String, TreeMap<BigInteger, ZipEntry>> pages = new HashMap<>();

    public SnapshotZip(Path zip) throws IOException {
        this.zf = new ZipFile(zip.toFile(), Charset.forName("IBM437"));
        List<ZipEntry> entries = new ArrayList<>();
        Set<String> tops = new HashSet<>();
        for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
            ZipEntry e = en.nextElement();
            entries.add(e);
            tops.add(PyText.split1(e.getName(), "/")[0]);
        }
        if (tops.size() != 1) {
            zf.close();
            throw new Stop("zip 맨 위 폴더가 하나가 아니다");
        }
        String pre = tops.iterator().next() + "/";
        for (ZipEntry e : entries) {
            String n = e.getName();
            if (!n.startsWith(pre) || n.endsWith("/")) {
                continue;
            }
            String inner = n.substring(pre.length());
            if (!inner.startsWith("raw/")) {
                continue;
            }
            Matcher m = PAGE.matcher(inner);
            if (m.matches()) {
                pages.computeIfAbsent(key(m.group(1), m.group(2), m.group(3)), k -> new TreeMap<>())
                        .put(new BigInteger(m.group(4)), e);
            }
        }
    }

    static String key(String api, String code, String ym) {
        return api + "|" + code + "|" + ym;
    }

    /** zip 안에 쪽이 하나라도 있는 묶음 {api, 코드, 달}, 열쇠 글 차례로(4단계 diff가 쓴다). */
    public List<String[]> bundles() {
        List<String> keys = new ArrayList<>(pages.keySet());
        keys.sort(null);
        List<String[]> out = new ArrayList<>();
        for (String k : keys) {
            out.add(k.split("\\|", -1));
        }
        return out;
    }

    @Override
    public int pageCount(String api, String code, String ym) {
        TreeMap<BigInteger, ZipEntry> p = pages.get(key(api, code, ym));
        return p == null ? 0 : p.size();
    }

    @Override
    public Iterable<Page> pages(String api, String code, String ym) {
        TreeMap<BigInteger, ZipEntry> p = pages.getOrDefault(key(api, code, ym), new TreeMap<>());
        return () -> new Iterator<>() {
            private final Iterator<Map.Entry<BigInteger, ZipEntry>> it = p.entrySet().iterator();

            @Override
            public boolean hasNext() {
                return it.hasNext();
            }

            @Override
            public Page next() {
                Map.Entry<BigInteger, ZipEntry> e = it.next();
                return new Page(e.getKey(), readPage(e.getValue()));
            }
        };
    }

    private List<Map<String, String>> readPage(ZipEntry e) {
        byte[] xml;
        try (InputStream in = new GZIPInputStream(zf.getInputStream(e))) {
            xml = in.readAllBytes();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return parsePage(xml, e.getName());
    }

    /** 쪽 하나: totalCount와 거래 항목들(파이썬 read_page의 (total, items)). */
    public record PageData(BigInteger total, List<Map<String, String>> items) {}

    /** 쪽 하나의 거래 항목들. 파이썬 read_page와 같은 곳에서 멈춘다. 글에는 zip 안 이름만 넣는다. */
    public static List<Map<String, String>> parsePage(byte[] xml, String name) {
        return readPage(xml, name).items();
    }

    /** 쪽 하나를 읽어 totalCount와 항목을 낸다. parsePage와 같은 곳에서 멈춘다(3단계 원문 확인이 totalCount를 쓴다). */
    public static PageData readPage(byte[] xml, String name) {
        checkEncoding(xml, name);
        Document doc;
        try {
            doc = builder().parse(new ByteArrayInputStream(xml));
        } catch (SAXParseException ex) {
            String m = ex.getMessage() == null ? "" : ex.getMessage();
            if (m.contains("DOCTYPE")) {
                throw new Stop(name + ": DOCTYPE이 든 쪽은 받지 않는다(자바가 더 엄격한 곳)");
            }
            throw new Stop(name + ": XML을 풀지 못했다(줄 " + ex.getLineNumber() + ", 칸 " + ex.getColumnNumber() + ")");
        } catch (SAXException ex) {
            throw new Stop(name + ": XML을 풀지 못했다");
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        Element root = doc.getDocumentElement();
        if (!name(root).equals("response")) {
            throw new Stop(name + ": response가 아니다");
        }
        String rc = PyText.strip(findText(root, "header", "resultCode"));
        if (!rc.equals("00") && !rc.equals("000")) {
            throw new Stop(name + ": resultCode가 00·000이 아니다");
        }
        String total = PyText.strip(findText(root, "body", "totalCount"));
        BigInteger totalValue = PyText.readDigits(total);
        if (totalValue == null) {
            throw new Stop(name + ": totalCount가 숫자가 아니다");
        }
        List<Map<String, String>> items = new ArrayList<>();
        for (Element body : children(root, "body")) {
            for (Element its : children(body, "items")) {
                for (Element item : children(its, "item")) {
                    Map<String, String> m = new LinkedHashMap<>();
                    for (Element c : children(item, null)) {
                        m.put(name(c), text(c));
                    }
                    items.add(m);
                }
            }
        }
        return new PageData(totalValue, items);
    }

    /** 받기의 응답 가르기용: 풀리면 맨 위 요소, 풀리지 않으면 null(파이썬 ET.ParseError). DOCTYPE도 풀리지 않음으로 본다. */
    public static Element tryParse(byte[] xml) {
        try {
            return builder().parse(new ByteArrayInputStream(xml)).getDocumentElement();
        } catch (SAXException | IOException ex) {
            return null;
        }
    }

    /** 바이트 순서 표시와 XML 선언을 보고 UTF-8이 아니면 멈춘다(자바가 더 엄격한 곳). */
    static void checkEncoding(byte[] x, String name) {
        if (x.length >= 2 && (x[0] == 0 || x[1] == 0 || (x[0] == (byte) 0xFE && x[1] == (byte) 0xFF)
                || (x[0] == (byte) 0xFF && x[1] == (byte) 0xFE))) {
            throw new Stop(name + ": UTF-16 쪽은 받지 않는다(자바가 더 엄격한 곳)");
        }
        int start = (x.length >= 3 && x[0] == (byte) 0xEF && x[1] == (byte) 0xBB && x[2] == (byte) 0xBF) ? 3 : 0;
        String head = new String(x, start, Math.min(x.length - start, 300), StandardCharsets.ISO_8859_1);
        if (head.startsWith("<?xml")) {
            int e = head.indexOf("?>");
            Matcher m = ENCODING.matcher(e < 0 ? head : head.substring(0, e));
            if (m.find() && !m.group(1).equalsIgnoreCase("UTF-8")) {
                throw new Stop(name + ": 인코딩 선언이 UTF-8이 아니다(자바가 더 엄격한 곳)");
            }
        }
    }

    private static final ThreadLocal<DocumentBuilder> BUILDER = ThreadLocal.withInitial(SnapshotZip::newBuilder);

    private static DocumentBuilder builder() {
        return BUILDER.get();
    }

    private static DocumentBuilder newBuilder() {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) {}

                @Override
                public void error(SAXParseException e) throws SAXException {
                    throw e;
                }

                @Override
                public void fatalError(SAXParseException e) throws SAXException {
                    throw e;
                }
            });
            return b;
        } catch (ParserConfigurationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** ElementTree의 tag: 이름공간이 없으면 이름, 있으면 {uri}이름. */
    public static String name(Node n) {
        String ns = n.getNamespaceURI();
        String local = n.getLocalName() != null ? n.getLocalName() : n.getNodeName();
        return ns == null ? local : "{" + ns + "}" + local;
    }

    /** ElementTree의 text(없으면 빈 글): 첫 자식 요소 앞의 글과 CDATA를 잇는다. 주석과 처리 지시는 건너뛴다. */
    public static String text(Element e) {
        StringBuilder b = new StringBuilder();
        for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
            short t = c.getNodeType();
            if (t == Node.ELEMENT_NODE) {
                break;
            }
            if (t == Node.TEXT_NODE || t == Node.CDATA_SECTION_NODE) {
                b.append(c.getNodeValue());
            }
        }
        return b.toString();
    }

    /** 자식 요소(이름이 null이면 모두) 차례대로. */
    public static List<Element> children(Element e, String name) {
        List<Element> out = new ArrayList<>();
        for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c.getNodeType() == Node.ELEMENT_NODE && (name == null || name(c).equals(name))) {
                out.add((Element) c);
            }
        }
        return out;
    }

    /** ElementTree root.findtext("./a/b") or "": a 아래 b를 차례로 찾아 처음 것의 글. */
    public static String findText(Element root, String a, String b) {
        for (Element x : children(root, a)) {
            for (Element y : children(x, b)) {
                return text(y);
            }
        }
        return "";
    }

    @Override
    public void close() throws IOException {
        zf.close();
    }
}
