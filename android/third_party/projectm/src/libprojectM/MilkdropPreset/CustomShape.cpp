#include "CustomShape.hpp"

#include "PresetFileParser.hpp"

#include <Renderer/TextureManager.hpp>
#include <Renderer/RenderItem.hpp>

#include <vector>

namespace libprojectM {
namespace MilkdropPreset {

CustomShape::CustomShape(PresetState& presetState)
    : m_presetState(presetState)
    , m_perFrameContext(presetState.globalMemory, &presetState.globalRegisters)
{
    std::vector<TexturedPoint> vertexData;
    vertexData.resize(102);

    glGenVertexArrays(1, &m_vaoIdTextured);
    glGenBuffers(1, &m_vboIdTextured);

    glGenVertexArrays(1, &m_vaoIdUntextured);
    glGenBuffers(1, &m_vboIdUntextured);

    glBindVertexArray(m_vaoIdTextured);
    glBindBuffer(GL_ARRAY_BUFFER, m_vboIdTextured);

    glEnableVertexAttribArray(0);
    glEnableVertexAttribArray(1);
    glEnableVertexAttribArray(2);

    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(TexturedPoint), reinterpret_cast<void*>(offsetof(TexturedPoint, x))); // Position
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(TexturedPoint), reinterpret_cast<void*>(offsetof(TexturedPoint, r))); // Color
    glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, sizeof(TexturedPoint), reinterpret_cast<void*>(offsetof(TexturedPoint, u))); // Texture coordinate

    glBufferData(GL_ARRAY_BUFFER, sizeof(TexturedPoint) * vertexData.size(), vertexData.data(), GL_STREAM_DRAW);

    glBindVertexArray(m_vaoIdUntextured);
    glBindBuffer(GL_ARRAY_BUFFER, m_vboIdUntextured);

    glEnableVertexAttribArray(0);
    glEnableVertexAttribArray(1);

    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(TexturedPoint), reinterpret_cast<void*>(offsetof(TexturedPoint, x))); // Position
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(TexturedPoint), reinterpret_cast<void*>(offsetof(TexturedPoint, r))); // Color

    glBufferData(GL_ARRAY_BUFFER, sizeof(TexturedPoint) * vertexData.size(), vertexData.data(), GL_STREAM_DRAW);

    RenderItem::Init();

    m_perFrameContext.RegisterBuiltinVariables();
}

CustomShape::~CustomShape()
{
    glDeleteBuffers(1, &m_vboIdTextured);
    glDeleteVertexArrays(1, &m_vaoIdTextured);

    glDeleteBuffers(1, &m_vboIdUntextured);
    glDeleteVertexArrays(1, &m_vaoIdUntextured);
}

void CustomShape::InitVertexAttrib()
{
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, nullptr); // points
    glDisableVertexAttribArray(1);

    std::vector<Point> vertexData;
    vertexData.resize(100);
    glBufferData(GL_ARRAY_BUFFER, sizeof(Point) * vertexData.size(), vertexData.data(), GL_STREAM_DRAW);
}

void CustomShape::Initialize(PresetFileParser& parsedFile, int index)
{
    std::string const shapecodePrefix = "shapecode_" + std::to_string(index) + "_";

    m_index = index;
    m_enabled = parsedFile.GetBool(shapecodePrefix + "enabled", m_enabled);
    m_sides = parsedFile.GetInt(shapecodePrefix + "sides", m_sides);
    m_additive = parsedFile.GetBool(shapecodePrefix + "additive", m_additive);
    m_thickOutline = parsedFile.GetBool(shapecodePrefix + "thickOutline", m_thickOutline);
    m_textured = parsedFile.GetBool(shapecodePrefix + "textured", m_textured);
    m_instances = parsedFile.GetInt(shapecodePrefix + "num_inst", m_instances);
    m_x = parsedFile.GetFloat(shapecodePrefix + "x", m_x);
    m_y = parsedFile.GetFloat(shapecodePrefix + "y", m_y);
    m_radius = parsedFile.GetFloat(shapecodePrefix + "rad", m_radius);
    m_angle = parsedFile.GetFloat(shapecodePrefix + "ang", m_angle);
    m_tex_ang = parsedFile.GetFloat(shapecodePrefix + "tex_ang", m_tex_ang);
    m_tex_zoom = parsedFile.GetFloat(shapecodePrefix + "tex_zoom", m_tex_zoom);
    m_r = parsedFile.GetFloat(shapecodePrefix + "r", m_r);
    m_g = parsedFile.GetFloat(shapecodePrefix + "g", m_g);
    m_b = parsedFile.GetFloat(shapecodePrefix + "b", m_b);
    m_a = parsedFile.GetFloat(shapecodePrefix + "a", m_a);
    m_r2 = parsedFile.GetFloat(shapecodePrefix + "r2", m_r2);
    m_g2 = parsedFile.GetFloat(shapecodePrefix + "g2", m_g2);
    m_b2 = parsedFile.GetFloat(shapecodePrefix + "b2", m_b2);
    m_a2 = parsedFile.GetFloat(shapecodePrefix + "a2", m_a2);
    m_border_r = parsedFile.GetFloat(shapecodePrefix + "border_r", m_border_r);
    m_border_g = parsedFile.GetFloat(shapecodePrefix + "border_g", m_border_g);
    m_border_b = parsedFile.GetFloat(shapecodePrefix + "border_b", m_border_b);
    m_border_a = parsedFile.GetFloat(shapecodePrefix + "border_a", m_border_a);

    // projectM addition: texture name to use for rendering the shape
    m_image = parsedFile.GetString(shapecodePrefix + "image", "");
}

void CustomShape::CompileCodeAndRunInitExpressions()
{
    m_perFrameContext.LoadStateVariables(m_presetState, *this, 0);
    m_perFrameContext.EvaluateInitCode(m_presetState.customShapeInitCode[m_index], *this);

    for (int t = 0; t < TVarCount; t++)
    {
        m_tValuesAfterInitCode[t] = *m_perFrameContext.t_vars[t];
    }

    m_perFrameContext.CompilePerFrameCode(m_presetState.customShapePerFrameCode[m_index], *this);
}

// HY300 PATCH: batched Draw(), see CustomShape.hpp. Same geometry, colours, blend and order as
// upstream; only the upload and the number of draw calls change.
void CustomShape::AddBatch(BatchKind kind, bool additive, GLint first, GLsizei count)
{
    if (!m_batchCommands.empty())
    {
        auto& last = m_batchCommands.back();
        if (last.kind == kind && last.additive == additive && last.first + last.count == first)
        {
            last.count += count;
            return;
        }
    }
    m_batchCommands.push_back({kind, additive, first, count});
}

void CustomShape::Draw()
{
    static constexpr float pi = 3.141592653589793f;

    if (!m_enabled)
    {
        return;
    }

    m_batchVertices.clear();
    m_batchCommands.clear();

    TexturedPoint ring[101];
    ShapeVertex points[100];

    // Texture choice is per shape (the "image" key), not per instance.
    auto textureAspectY = m_presetState.renderContext.aspectY;
    if (!m_image.empty() && !m_presetState.renderContext.textureManager->GetTexture(m_image).Empty())
    {
        textureAspectY = 1.0f;
    }

    // Need to use +/- 1.0 here instead of 2.0 used in Milkdrop to achieve the same rendering result.
    const auto incrementX = 1.0f / static_cast<float>(m_presetState.renderContext.viewportSizeX);
    const auto incrementY = 1.0f / static_cast<float>(m_presetState.renderContext.viewportSizeY);

    for (int instance = 0; instance < m_instances; instance++)
    {
        m_perFrameContext.LoadStateVariables(m_presetState, *this, instance);
        m_perFrameContext.ExecutePerFrameCode();

        int sides = static_cast<int>(*m_perFrameContext.sides);
        if (sides < 3)
        {
            sides = 3;
        }
        if (sides > 100)
        {
            sides = 100;
        }

        const bool additive = static_cast<int>(*m_perFrameContext.additive) != 0;
        const bool textured = static_cast<int>(*m_perFrameContext.textured) != 0;

        TexturedPoint center;
        center.x = static_cast<float>(*m_perFrameContext.x * 2.0 - 1.0);
        center.y = static_cast<float>(*m_perFrameContext.y * -2.0 + 1.0);
        center.u = 0.5f;
        center.v = 0.5f;
        center.r = Renderer::color_modulo(*m_perFrameContext.r);
        center.g = Renderer::color_modulo(*m_perFrameContext.g);
        center.b = Renderer::color_modulo(*m_perFrameContext.b);
        center.a = Renderer::color_modulo(*m_perFrameContext.a);

        const float r2 = Renderer::color_modulo(*m_perFrameContext.r2);
        const float g2 = Renderer::color_modulo(*m_perFrameContext.g2);
        const float b2 = Renderer::color_modulo(*m_perFrameContext.b2);
        const float a2 = Renderer::color_modulo(*m_perFrameContext.a2);
        const float rad = static_cast<float>(*m_perFrameContext.rad);
        const float ang = static_cast<float>(*m_perFrameContext.ang);
        const float texAng = static_cast<float>(*m_perFrameContext.tex_ang);
        const float texZoom = static_cast<float>(*m_perFrameContext.tex_zoom);

        for (int i = 0; i < sides; i++)
        {
            const float cornerProgress = static_cast<float>(i) / static_cast<float>(sides);
            const float angle = cornerProgress * pi * 2.0f + ang + pi * 0.25f;

            // Todo (upstream): aspect ratio issue, everything gets squashed horizontally if Y > x.
            ring[i].x = center.x + rad * cosf(angle) * m_presetState.renderContext.aspectY;
            ring[i].y = center.y + rad * sinf(angle);
            ring[i].r = r2;
            ring[i].g = g2;
            ring[i].b = b2;
            ring[i].a = a2;
            if (textured)
            {
                const float texAngle = cornerProgress * pi * 2.0f + texAng + pi * 0.25f;
                ring[i].u = 0.5f + 0.5f * cosf(texAngle) / texZoom * textureAspectY;
                ring[i].v = 1.0f - (0.5f - 0.5f * sinf(texAngle) / texZoom); // Vertical flip required!
            }
            else
            {
                ring[i].u = 0.0f;
                ring[i].v = 0.0f;
            }
        }

        // The fan (center, 1..sides, 1) as a triangle list, so instances can share one draw call.
        const auto fillFirst = static_cast<GLint>(m_batchVertices.size());
        for (int i = 0; i < sides; i++)
        {
            m_batchVertices.push_back(center);
            m_batchVertices.push_back(ring[i]);
            m_batchVertices.push_back(ring[(i + 1) % sides]);
        }
        AddBatch(textured ? BatchKind::FillTextured : BatchKind::FillUntextured, additive,
                 fillFirst, static_cast<GLsizei>(sides * 3));

        if (*m_perFrameContext.border_a > 0.0001f)
        {
            TexturedPoint border;
            border.r = static_cast<float>(*m_perFrameContext.border_r);
            border.g = static_cast<float>(*m_perFrameContext.border_g);
            border.b = static_cast<float>(*m_perFrameContext.border_b);
            border.a = static_cast<float>(*m_perFrameContext.border_a);

            for (int i = 0; i < sides; i++)
            {
                points[i].x = ring[i].x;
                points[i].y = ring[i].y;
            }

            // Thick outline: drawn four times with slight offsets (top left, top right,
            // bottom right, bottom left), cumulative like upstream.
            const auto iterations = m_thickOutline ? 4 : 1;
            const auto lineFirst = static_cast<GLint>(m_batchVertices.size());
            for (auto iteration = 0; iteration < iterations; iteration++)
            {
                for (auto j = 0; j < sides; j++)
                {
                    if (iteration == 1)
                    {
                        points[j].x += incrementX;
                    }
                    else if (iteration == 2)
                    {
                        points[j].y += incrementY;
                    }
                    else if (iteration == 3)
                    {
                        points[j].x -= incrementX;
                    }
                }
                for (auto j = 0; j < sides; j++)
                {
                    const auto& p0 = points[j];
                    const auto& p1 = points[(j + 1) % sides];
                    border.x = p0.x;
                    border.y = p0.y;
                    m_batchVertices.push_back(border);
                    border.x = p1.x;
                    border.y = p1.y;
                    m_batchVertices.push_back(border);
                }
            }
            AddBatch(BatchKind::Outline, additive, lineFirst, static_cast<GLsizei>(iterations * sides * 2));
        }
    }

    if (m_batchCommands.empty())
    {
        return;
    }

    glEnable(GL_BLEND);

    // One upload per shape and frame. glBufferData orphans the old storage instead of making the
    // driver copy a buffer that earlier draws still read.
    glBindVertexArray(m_vaoIdTextured);
    glBindBuffer(GL_ARRAY_BUFFER, m_vboIdTextured);
    glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(sizeof(TexturedPoint) * m_batchVertices.size()),
                 m_batchVertices.data(), GL_STREAM_DRAW);

    bool textureBound = false;
    int boundShader = -1;
    int boundBlend = -1;
    glLineWidth(1);
#ifndef USE_GLES
    glEnable(GL_LINE_SMOOTH);
#endif

    for (const auto& cmd : m_batchCommands)
    {
        const int blend = cmd.additive ? 1 : 0;
        if (blend != boundBlend)
        {
            glBlendFunc(GL_SRC_ALPHA, cmd.additive ? GL_ONE : GL_ONE_MINUS_SRC_ALPHA);
            boundBlend = blend;
        }

        if (cmd.kind == BatchKind::FillTextured)
        {
            if (boundShader != 1)
            {
                m_presetState.texturedShader.Bind();
                m_presetState.texturedShader.SetUniformMat4x4("vertex_transformation", PresetState::orthogonalProjection);
                m_presetState.texturedShader.SetUniformInt("texture_sampler", 0);
                boundShader = 1;
            }
            if (!textureBound)
            {
                // Textured shape, either main texture or texture from "image" key
                bool haveImage = false;
                if (!m_image.empty())
                {
                    auto desc = m_presetState.renderContext.textureManager->GetTexture(m_image);
                    if (!desc.Empty())
                    {
                        desc.Bind(0, m_presetState.texturedShader);
                        haveImage = true;
                    }
                }
                if (!haveImage)
                {
                    assert(!m_presetState.mainTexture.expired());
                    m_presetState.mainTexture.lock()->Bind(0);
                }
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
                textureBound = true;
            }
            glDrawArrays(GL_TRIANGLES, cmd.first, cmd.count);
        }
        else
        {
            if (boundShader != 0)
            {
                m_presetState.untexturedShader.Bind();
                m_presetState.untexturedShader.SetUniformMat4x4("vertex_transformation", PresetState::orthogonalProjection);
                m_presetState.untexturedShader.SetUniformFloat("vertex_point_size", 1.0f);
                boundShader = 0;
            }
            glDrawArrays(cmd.kind == BatchKind::Outline ? GL_LINES : GL_TRIANGLES, cmd.first, cmd.count);
        }
    }

    if (textureBound)
    {
        glBindTexture(GL_TEXTURE_2D, 0);
        Renderer::Sampler::Unbind(0);
    }

    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glBindVertexArray(0);

#ifndef USE_GLES
    glDisable(GL_LINE_SMOOTH);
#endif
    glDisable(GL_BLEND);

    Renderer::Shader::Unbind();
}

} // namespace MilkdropPreset
} // namespace libprojectM
